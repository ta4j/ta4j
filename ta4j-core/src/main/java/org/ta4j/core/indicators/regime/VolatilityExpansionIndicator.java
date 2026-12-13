/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Volatility expansion: the log ratio of short-window to long-window realized
 * volatility.
 *
 * <pre>
 * value[i] = ln(RV_short[i] / RV_long[i])
 * </pre>
 *
 * <p>
 * Zero means the recent bars are as volatile as the longer baseline; positive
 * values mean volatility is expanding, which often accompanies the end of an
 * orderly trend. The defaults are 10 and 60 bars. Both windows end at the
 * evaluated bar, so the value is causal. Values are {@code NaN} during warm-up
 * ({@code longBarCount} bars) and when either volatility is zero or undefined.
 * Each bar costs O(1) for sequential reads.
 *
 * @see RealizedVolatilityIndicator
 * @see VolatilityOfVolatilityIndicator
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class VolatilityExpansionIndicator extends CachedIndicator<Num> {

    /** Default short realized-volatility window. */
    public static final int DEFAULT_SHORT_BAR_COUNT = 10;

    /** Default long realized-volatility window. */
    public static final int DEFAULT_LONG_BAR_COUNT = 60;

    private final Indicator<Num> priceIndicator;
    private final int shortBarCount;
    private final int longBarCount;
    private final transient RealizedVolatilityIndicator shortVolatility;
    private final transient RealizedVolatilityIndicator longVolatility;

    /**
     * Creates volatility expansion of close prices with 10- and 60-bar windows.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public VolatilityExpansionIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), DEFAULT_SHORT_BAR_COUNT, DEFAULT_LONG_BAR_COUNT);
    }

    /**
     * Creates volatility expansion of a price indicator.
     *
     * @param priceIndicator positive price source
     * @param shortBarCount  short realized-volatility window (at least 1)
     * @param longBarCount   long realized-volatility window (greater than
     *                       {@code shortBarCount})
     * @since 0.30.2
     */
    public VolatilityExpansionIndicator(Indicator<Num> priceIndicator, int shortBarCount, int longBarCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (shortBarCount < 1) {
            throw new IllegalArgumentException("shortBarCount must be >= 1");
        }
        if (longBarCount <= shortBarCount) {
            throw new IllegalArgumentException("longBarCount must be > shortBarCount");
        }
        this.priceIndicator = priceIndicator;
        this.shortBarCount = shortBarCount;
        this.longBarCount = longBarCount;
        this.shortVolatility = new RealizedVolatilityIndicator(priceIndicator, shortBarCount);
        this.longVolatility = new RealizedVolatilityIndicator(priceIndicator, longBarCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num shortValue = shortVolatility.getValue(index);
        Num longValue = longVolatility.getValue(index);
        if (!Num.isFinite(shortValue) || !Num.isFinite(longValue) || !shortValue.isPositive()
                || !longValue.isPositive()) {
            return NaN.NaN;
        }
        Num ratio = shortValue.dividedBy(longValue).log();
        return Num.isFinite(ratio) ? ratio : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return Math.max(shortVolatility.getCountOfUnstableBars(), longVolatility.getCountOfUnstableBars());
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the short realized-volatility window
     * @since 0.30.2
     */
    public int getShortBarCount() {
        return shortBarCount;
    }

    /**
     * @return the long realized-volatility window
     * @since 0.30.2
     */
    public int getLongBarCount() {
        return longBarCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " shortBarCount: " + shortBarCount + " longBarCount: " + longBarCount;
    }
}
