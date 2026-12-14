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
import org.ta4j.core.indicators.statistics.StandardDeviationIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Volatility of volatility: the population standard deviation of short-window
 * realized volatility over a longer trailing window.
 *
 * <pre>
 * value[i] = stdev(RV_volatility[i - barCount + 1 .. i])
 * </pre>
 *
 * <p>
 * It rises when volatility itself becomes unstable, a companion to
 * {@link VolatilityExpansionIndicator}. The defaults are a 10-bar realized
 * volatility and a 60-bar standard deviation. Values are {@code NaN} during
 * warm-up ({@code volatilityBarCount + barCount - 1} bars) and when the window
 * holds an undefined volatility. Each bar costs O(1) for sequential reads.
 *
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class VolatilityOfVolatilityIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> priceIndicator;
    private final int volatilityBarCount;
    private final int barCount;
    private final transient RealizedVolatilityIndicator volatility;
    private final transient StandardDeviationIndicator volatilityDeviation;

    /**
     * Creates volatility of 10-bar realized volatility over 60 bars of close
     * prices.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public VolatilityOfVolatilityIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), VolatilityExpansionIndicator.DEFAULT_SHORT_BAR_COUNT,
                VolatilityExpansionIndicator.DEFAULT_LONG_BAR_COUNT);
    }

    /**
     * Creates volatility of volatility of a price indicator.
     *
     * @param priceIndicator     positive price source
     * @param volatilityBarCount realized-volatility window (at least 1)
     * @param barCount           standard-deviation window (at least 2)
     * @since 0.30.2
     */
    public VolatilityOfVolatilityIndicator(Indicator<Num> priceIndicator, int volatilityBarCount, int barCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (volatilityBarCount < 1) {
            throw new IllegalArgumentException("volatilityBarCount must be >= 1");
        }
        if (barCount < 2) {
            throw new IllegalArgumentException("barCount must be >= 2");
        }
        this.priceIndicator = priceIndicator;
        this.volatilityBarCount = volatilityBarCount;
        this.barCount = barCount;
        this.volatility = new RealizedVolatilityIndicator(priceIndicator, volatilityBarCount);
        this.volatilityDeviation = new StandardDeviationIndicator(volatility, barCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num value = volatilityDeviation.getValue(index);
        return Num.isFinite(value) ? value : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return volatility.getCountOfUnstableBars() + barCount - 1;
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the realized-volatility window
     * @since 0.30.2
     */
    public int getVolatilityBarCount() {
        return volatilityBarCount;
    }

    /**
     * @return the standard-deviation window
     * @since 0.30.2
     */
    public int getBarCount() {
        return barCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " volatilityBarCount: " + volatilityBarCount + " barCount: " + barCount;
    }
}
