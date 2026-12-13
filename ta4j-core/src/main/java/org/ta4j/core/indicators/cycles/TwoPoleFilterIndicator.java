/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.cycles;

import static org.ta4j.core.num.NaN.NaN;

import java.util.Objects;

import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Raw state of a causal second-order (two-pole) recursive filter.
 *
 * <p>
 * Computes
 * {@code y[i] = b0*x[i] + b1*x[i-1] + b2*x[i-2] + a1*y[i-1] + a2*y[i-2]} from
 * the first retained bar, without hiding a warm-up period; the public
 * indicators in this package publish these values once they are stable.
 *
 * <p>
 * The recursion needs two earlier bars. The first two bars of a chain, and any
 * bar whose two earlier inputs or outputs are not finite, are seeded instead:
 * with the current source value ({@link Seed#SOURCE}) or with zero
 * ({@link Seed#ZERO}). Seeding after a non-finite value lets the filter recover
 * instead of propagating {@code NaN} forever. Earlier inputs are only read from
 * retained bars, so a bounded series never reads removed history: a chain that
 * reaches the retained head is seeded there.
 *
 * <p>
 * The recurrence is evaluated in the algebraically identical difference form
 * {@code y[i] = y[i-1] + b0*(x[i]-x[i-1]) + (b0+b1)*(x[i-1]-x[i-2]) + (b0+b1+b2)*x[i-2] + (a1-1)*(y[i-1]-y[i-2]) + (a1-1+a2)*y[i-2]},
 * whose terms stay small for large finite inputs: a constant input reaches its
 * steady state without intermediate overflow, even near
 * {@link Double#MAX_VALUE}. A bar whose arithmetic fails (for example a strict
 * {@link java.math.MathContext} that cannot round) or whose result is not
 * finite yields {@code NaN}; the next bars are then seeded as described above.
 *
 * <p>
 * Package-private support type for {@link SuperSmootherIndicator} and
 * {@link RoofingFilterIndicator}; it is not serialized and is rebuilt by their
 * constructors.
 */
final class TwoPoleFilterIndicator extends RecursiveCachedIndicator<Num> {

    /** How a chain starts when two earlier values are unavailable. */
    enum Seed {
        /** Start from the current source value (low-pass filters). */
        SOURCE,
        /** Start from zero (high-pass filters, whose output oscillates around 0). */
        ZERO
    }

    private final Indicator<Num> source;
    private final Seed seed;
    // Coefficients of the difference form (see the class Javadoc).
    private final Num inputStep;
    private final Num inputCurve;
    private final Num inputLevel;
    private final Num outputStep;
    private final Num outputLevel;

    private TwoPoleFilterIndicator(Indicator<Num> source, Seed seed, double b0, double b1, double b2, double a1,
            double a2) {
        super(Objects.requireNonNull(source, "source must not be null"));
        this.source = source;
        this.seed = seed;
        NumFactory numFactory = getBarSeries().numFactory();
        // Combined in double, like the coefficients themselves, so construction
        // needs no rounding under a strict MathContext.
        this.inputStep = numFactory.numOf(b0);
        this.inputCurve = numFactory.numOf(b0 + b1);
        this.inputLevel = numFactory.numOf(b0 + b1 + b2);
        this.outputStep = numFactory.numOf(a1 - 1d);
        this.outputLevel = numFactory.numOf(a1 - 1d + a2);
    }

    /**
     * Ehlers' two-pole Super Smoother low-pass filter.
     *
     * <p>
     * {@code a = exp(-sqrt(2)*pi/period)}, {@code c2 = 2*a*cos(sqrt(2)*pi/period)},
     * {@code c3 = -a*a}, {@code c1 = 1 - c2 - c3} and
     * {@code y = c1*(x + x[1])/2 + c2*y[1] + c3*y[2]}.
     *
     * @param source source values
     * @param period critical period in bars
     * @return the filter state
     */
    static TwoPoleFilterIndicator superSmoother(Indicator<Num> source, int period) {
        double angle = Math.sqrt(2d) * Math.PI / period;
        double a = Math.exp(-angle);
        double c2 = 2d * a * Math.cos(angle);
        double c3 = -a * a;
        double c1 = 1d - c2 - c3;
        return new TwoPoleFilterIndicator(source, Seed.SOURCE, c1 / 2d, c1 / 2d, 0d, c2, c3);
    }

    /**
     * Ehlers' two-pole high-pass filter.
     *
     * <p>
     * {@code alpha = (cos(t) + sin(t) - 1)/cos(t)} with
     * {@code t = 2*pi*(sqrt(2)/2)/period}, and
     * {@code y = (1 - alpha/2)^2*(x - 2*x[1] + x[2]) + 2*(1 - alpha)*y[1] - (1 - alpha)^2*y[2]}.
     *
     * @param source source values
     * @param period critical period in bars; must keep {@code cos(t)} positive
     * @return the filter state
     */
    static TwoPoleFilterIndicator highPass(Indicator<Num> source, int period) {
        double angle = 2d * Math.PI * (Math.sqrt(2d) / 2d) / period;
        double cos = Math.cos(angle);
        double alpha = (cos + Math.sin(angle) - 1d) / cos;
        double gain = (1d - alpha / 2d) * (1d - alpha / 2d);
        double decay = 1d - alpha;
        return new TwoPoleFilterIndicator(source, Seed.ZERO, gain, -2d * gain, gain, 2d * decay, -decay * decay);
    }

    @Override
    protected Num calculate(int index) {
        for (int attempt = 0;; attempt++) {
            if (seriesChangeRetriesExhausted(attempt)) {
                return NaN;
            }
            int beginIndex = getBarSeries().getBeginIndex();
            if (beginIndex < 0) {
                return NaN;
            }
            Num value = index < beginIndex ? NaN : filter(index, beginIndex);
            if (getBarSeries().getBeginIndex() == beginIndex) {
                return value;
            }
            // The head advanced during the calculation, so an earlier input may
            // have been read from a bar that is now removed. Recompute against
            // the new head.
        }
    }

    private Num filter(int index, int beginIndex) {
        Num current = source.getValue(index);
        if (!Num.isFinite(current)) {
            return NaN;
        }
        if (index - 2 < beginIndex) {
            return seedValue(current);
        }
        Num previousOutput = getValue(index - 1);
        Num olderOutput = getValue(index - 2);
        Num previousInput = source.getValue(index - 1);
        Num olderInput = source.getValue(index - 2);
        if (!Num.isFinite(previousOutput) || !Num.isFinite(olderOutput) || !Num.isFinite(previousInput)
                || !Num.isFinite(olderInput)) {
            return seedValue(current);
        }
        try {
            Num change = inputStep.multipliedBy(current.minus(previousInput))
                    .plus(inputCurve.multipliedBy(previousInput.minus(olderInput)))
                    .plus(inputLevel.multipliedBy(olderInput))
                    .plus(outputStep.multipliedBy(previousOutput.minus(olderOutput)))
                    .plus(outputLevel.multipliedBy(olderOutput));
            Num value = previousOutput.plus(change);
            return Num.isFinite(value) ? value : NaN;
        } catch (ArithmeticException e) {
            // Data-dependent failure such as rounding a DecimalNum under a strict
            // MathContext: the value is undefined, not a caller error.
            return NaN;
        }
    }

    private Num seedValue(Num current) {
        return seed == Seed.SOURCE ? current : getBarSeries().numFactory().zero();
    }

    @Override
    public int getCountOfUnstableBars() {
        // Values are published by the public indicators, which declare warm-up.
        return source.getCountOfUnstableBars();
    }
}
