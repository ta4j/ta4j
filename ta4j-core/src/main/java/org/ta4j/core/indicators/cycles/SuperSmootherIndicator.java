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
 * Ehlers Super Smoother filter.
 *
 * <p>
 * A two-pole low-pass filter by John F. Ehlers. It removes price swings shorter
 * than {@code period} bars with less lag than a simple or exponential moving
 * average of similar smoothness:
 *
 * <pre>
 * a1   = exp(-sqrt(2) * pi / period)
 * c2   = 2 * a1 * cos(sqrt(2) * pi / period)
 * c3   = -a1 * a1
 * c1   = 1 - c2 - c3
 * Filt = c1 * (x + x[1]) / 2 + c2 * Filt[1] + c3 * Filt[2]
 * </pre>
 *
 * where {@code [n]} is the value {@code n} bars ago. The published code writes
 * {@code sqrt(2)} and {@code pi} as {@code 1.414} and {@code 3.14159} and takes
 * cosine arguments in degrees; this implementation uses the exact constants and
 * radians, which moves each coefficient by about 0.02%.
 *
 * <p>
 * The filter is causal: the value at an index only uses source values up to
 * that index. It starts from the source value on the first two bars, and
 * restarts the same way after a non-finite source value. Because the
 * coefficients sum to one, a constant source is returned unchanged. The first
 * {@link #getCountOfUnstableBars()} values are {@code NaN} while the start-up
 * transient decays.
 *
 * <p>
 * On a bounded series with a maximum bar count, read the indicator as bars
 * arrive: the recursion then continues across removed bars and matches an
 * unbounded series. If the bars it needs were removed before it read them, it
 * starts again from the first retained bar.
 *
 * @see <a href="https://www.mesasoftware.com/papers/PredictiveIndicators.pdf">
 *      J. F. Ehlers, Predictive Indicators for Effective Trading Strategies
 *      (2013), Code Listing 1</a>
 * @see "J. F. Ehlers, Cycle Analytics for Traders, Wiley, 2013"
 * @since 0.30.2
 */
public final class SuperSmootherIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> indicator;
    private final int period;
    private final transient Indicator<Num> filter;

    /**
     * Creates a Super Smoother of the close price.
     *
     * @param series the bar series
     * @param period the critical period in bars, at least 2 (Ehlers uses 10)
     * @throws IllegalArgumentException if {@code period < 2}
     * @since 0.30.2
     */
    public SuperSmootherIndicator(BarSeries series, int period) {
        this(new ClosePriceIndicator(Objects.requireNonNull(series, "series must not be null")), period);
    }

    /**
     * Creates a Super Smoother of any numeric indicator.
     *
     * @param indicator the source values
     * @param period    the critical period in bars, at least 2 (Ehlers uses 10)
     * @throws IllegalArgumentException if {@code period < 2}
     * @since 0.30.2
     */
    public SuperSmootherIndicator(Indicator<Num> indicator, int period) {
        this(indicator, period, TwoPoleFilterIndicator.superSmoother(validated(indicator, period), period));
    }

    private SuperSmootherIndicator(Indicator<Num> indicator, int period, Indicator<Num> filter) {
        super(filter);
        this.indicator = indicator;
        this.period = period;
        this.filter = filter;
    }

    private static Indicator<Num> validated(Indicator<Num> indicator, int period) {
        Objects.requireNonNull(indicator, "indicator must not be null");
        if (period < 2) {
            throw new IllegalArgumentException("period must be at least 2");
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
     * Returns the source warm-up plus {@code period} bars, after which the start-up
     * transient has largely decayed. The count saturates at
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
        return (long) indicator.getCountOfUnstableBars() + period;
    }

    /**
     * @return the critical period in bars
     * @since 0.30.2
     */
    public int getPeriod() {
        return period;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " period: " + period;
    }
}
