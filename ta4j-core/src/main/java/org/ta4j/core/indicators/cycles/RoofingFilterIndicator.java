/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.cycles;

import static org.ta4j.core.num.NaN.NaN;

import java.util.Objects;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.Num;

/**
 * Ehlers Roofing Filter.
 *
 * <p>
 * A band-pass filter by John F. Ehlers that keeps only cycles with periods
 * between {@code lowPassPeriod} and {@code highPassPeriod} bars. A two-pole
 * high-pass filter first removes the trend (cycles longer than
 * {@code highPassPeriod}), then a {@link SuperSmootherIndicator Super Smoother}
 * removes noise (cycles shorter than {@code lowPassPeriod}). The output
 * oscillates around zero and is meant as clean input for oscillators and cycle
 * measurements:
 *
 * <pre>
 * alpha1 = (cos(t) + sin(t) - 1) / cos(t),   t = 2 * pi * 0.707 / highPassPeriod
 * HP     = (1 - alpha1 / 2)^2 * (x - 2 * x[1] + x[2])
 *          + 2 * (1 - alpha1) * HP[1] - (1 - alpha1)^2 * HP[2]
 * Filt   = SuperSmoother(HP, lowPassPeriod)
 * </pre>
 *
 * where {@code [n]} is the value {@code n} bars ago. As with
 * {@link SuperSmootherIndicator}, this implementation uses exact constants and
 * radians where the published code uses {@code 0.707}, {@code 1.414},
 * {@code 3.14159} and degrees.
 *
 * <p>
 * The filter is causal. The high-pass stage starts from zero on the first two
 * bars and after a non-finite source value; a linear trend is removed exactly.
 * The first {@link #getCountOfUnstableBars()} values are {@code NaN} while the
 * start-up transient decays.
 *
 * <p>
 * On a bounded series with a maximum bar count, read the indicator as bars
 * arrive: the recursion then continues across removed bars and matches an
 * unbounded series. If the bars it needs were removed before it read them, it
 * starts again from the first retained bar.
 *
 * @see <a href="https://www.mesasoftware.com/papers/PredictiveIndicators.pdf">
 *      J. F. Ehlers, Predictive Indicators for Effective Trading Strategies
 *      (2013), Code Listing 2</a>
 * @see "J. F. Ehlers, Cycle Analytics for Traders, Wiley, 2013"
 * @since 0.30.2
 */
public final class RoofingFilterIndicator extends CachedIndicator<Num> {

    /** Ehlers' default high-pass critical period. */
    public static final int DEFAULT_HIGH_PASS_PERIOD = 48;

    /** Ehlers' default low-pass (Super Smoother) critical period. */
    public static final int DEFAULT_LOW_PASS_PERIOD = 10;

    private final Indicator<Num> indicator;
    private final int highPassPeriod;
    private final int lowPassPeriod;
    private final transient Indicator<Num> filter;

    /**
     * Creates a Roofing Filter of the close price with Ehlers' default periods (48
     * and 10 bars).
     *
     * @param series the bar series
     * @since 0.30.2
     */
    public RoofingFilterIndicator(BarSeries series) {
        this(series, DEFAULT_HIGH_PASS_PERIOD, DEFAULT_LOW_PASS_PERIOD);
    }

    /**
     * Creates a Roofing Filter of the close price.
     *
     * @param series         the bar series
     * @param highPassPeriod cycles longer than this many bars are removed, at least
     *                       3
     * @param lowPassPeriod  cycles shorter than this many bars are removed, at
     *                       least 2 and less than {@code highPassPeriod}
     * @throws IllegalArgumentException if a period is out of range
     * @since 0.30.2
     */
    public RoofingFilterIndicator(BarSeries series, int highPassPeriod, int lowPassPeriod) {
        this(new ClosePriceIndicator(Objects.requireNonNull(series, "series must not be null")), highPassPeriod,
                lowPassPeriod);
    }

    /**
     * Creates a Roofing Filter of any numeric indicator.
     *
     * @param indicator      the source values
     * @param highPassPeriod cycles longer than this many bars are removed, at least
     *                       3
     * @param lowPassPeriod  cycles shorter than this many bars are removed, at
     *                       least 2 and less than {@code highPassPeriod}
     * @throws IllegalArgumentException if a period is out of range
     * @since 0.30.2
     */
    public RoofingFilterIndicator(Indicator<Num> indicator, int highPassPeriod, int lowPassPeriod) {
        this(indicator, highPassPeriod, lowPassPeriod, TwoPoleFilterIndicator.superSmoother(
                TwoPoleFilterIndicator.highPass(validated(indicator, highPassPeriod, lowPassPeriod), highPassPeriod),
                lowPassPeriod));
    }

    private RoofingFilterIndicator(Indicator<Num> indicator, int highPassPeriod, int lowPassPeriod,
            Indicator<Num> filter) {
        super(filter);
        this.indicator = indicator;
        this.highPassPeriod = highPassPeriod;
        this.lowPassPeriod = lowPassPeriod;
        this.filter = filter;
    }

    private static Indicator<Num> validated(Indicator<Num> indicator, int highPassPeriod, int lowPassPeriod) {
        Objects.requireNonNull(indicator, "indicator must not be null");
        // A high-pass period of 3 or more keeps cos(t) positive in the alpha formula.
        if (highPassPeriod < 3) {
            throw new IllegalArgumentException("highPassPeriod must be at least 3");
        }
        if (lowPassPeriod < 2 || lowPassPeriod >= highPassPeriod) {
            throw new IllegalArgumentException("lowPassPeriod must be at least 2 and less than highPassPeriod");
        }
        return indicator;
    }

    @Override
    protected Num calculate(int index) {
        // Advance the filter during warm-up too, so a bounded series keeps the
        // recursion's history before its early bars are removed.
        Num value = filter.getValue(index);
        return index < warmUpBoundary() ? NaN : value;
    }

    /**
     * Returns the source warm-up plus both periods: the stages run in sequence, so
     * their start-up transients add up. The count saturates at
     * {@link Integer#MAX_VALUE}; extreme configurations then stay unstable for
     * every index.
     *
     * @return the first index with a stable value
     */
    @Override
    public int getCountOfUnstableBars() {
        return (int) Math.min(warmUpBoundary(), Integer.MAX_VALUE);
    }

    /** The exact warm-up boundary, in {@code long} so it cannot wrap. */
    private long warmUpBoundary() {
        return (long) indicator.getCountOfUnstableBars() + highPassPeriod + lowPassPeriod;
    }

    /**
     * @return the high-pass critical period in bars
     * @since 0.30.2
     */
    public int getHighPassPeriod() {
        return highPassPeriod;
    }

    /**
     * @return the low-pass critical period in bars
     * @since 0.30.2
     */
    public int getLowPassPeriod() {
        return lowPassPeriod;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " highPassPeriod: " + highPassPeriod + " lowPassPeriod: " + lowPassPeriod;
    }
}
