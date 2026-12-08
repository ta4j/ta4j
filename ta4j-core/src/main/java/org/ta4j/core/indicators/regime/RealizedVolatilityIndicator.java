/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.LogReturnIndicator;
import org.ta4j.core.indicators.numeric.NumericIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Per-bar realized volatility: the root mean square of the one-bar log returns
 * over a trailing window.
 *
 * <pre>
 * RV[i] = sqrt(mean(r[i - barCount + 1 .. i]^2)),  r[k] = ln(price[k] / price[k - 1])
 * </pre>
 *
 * <p>
 * The returns are not demeaned, as is usual for realized volatility, and the
 * value is not annualized. Values are {@code NaN} during warm-up (the first
 * {@code barCount} bars) and when the window holds an undefined return. Each
 * bar costs O(1) for sequential reads.
 *
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class RealizedVolatilityIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> priceIndicator;
    private final int barCount;
    private final transient SMAIndicator meanSquaredReturn;

    /**
     * Creates realized volatility of close prices.
     *
     * @param series   bar series
     * @param barCount number of one-bar returns in the window (at least 1)
     * @since 0.30.2
     */
    public RealizedVolatilityIndicator(BarSeries series, int barCount) {
        this(new ClosePriceIndicator(series), barCount);
    }

    /**
     * Creates realized volatility of a price indicator.
     *
     * @param priceIndicator positive price source
     * @param barCount       number of one-bar returns in the window (at least 1)
     * @since 0.30.2
     */
    public RealizedVolatilityIndicator(Indicator<Num> priceIndicator, int barCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (barCount < 1) {
            throw new IllegalArgumentException("barCount must be >= 1");
        }
        this.priceIndicator = priceIndicator;
        this.barCount = barCount;
        this.meanSquaredReturn = new SMAIndicator(NumericIndicator.of(new LogReturnIndicator(priceIndicator)).squared(),
                barCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num meanSquare = meanSquaredReturn.getValue(index);
        if (!Num.isFinite(meanSquare) || meanSquare.isNegative()) {
            return NaN.NaN;
        }
        Num volatility = meanSquare.sqrt();
        return Num.isFinite(volatility) ? volatility : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return meanSquaredReturn.getCountOfUnstableBars();
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the number of one-bar returns in the window
     * @since 0.30.2
     */
    public int getBarCount() {
        return barCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }
}
