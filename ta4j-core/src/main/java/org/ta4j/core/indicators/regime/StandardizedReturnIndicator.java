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
import org.ta4j.core.indicators.helpers.LogReturnIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * One-bar log return divided by the realized volatility of the bars before it.
 *
 * <pre>
 * value[i] = ln(price[i] / price[i - 1]) / RV[i - 1]
 * </pre>
 *
 * <p>
 * The volatility window ends one bar before the return, so a shock is measured
 * against the volatility that preceded it rather than damped by itself. On a
 * stable volatility regime the values have roughly unit variance, which makes
 * them a scale-free input for change-point models such as
 * {@link org.ta4j.core.indicators.forecast.ChangePointProbabilityIndicator}.
 * The default window is 60 bars. Values are {@code NaN} during warm-up
 * ({@code volatilityBarCount + 1} bars), when the return is undefined, and when
 * the preceding volatility is undefined or zero. An unchanged price with
 * positive preceding volatility is a valid zero.
 *
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class StandardizedReturnIndicator extends CachedIndicator<Num> {

    /** Default realized-volatility window. */
    public static final int DEFAULT_VOLATILITY_BAR_COUNT = 60;

    private final Indicator<Num> priceIndicator;
    private final int volatilityBarCount;
    private final transient LogReturnIndicator logReturn;
    private final transient RealizedVolatilityIndicator volatility;

    /**
     * Creates standardized close-price returns with a 60-bar volatility window.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public StandardizedReturnIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), DEFAULT_VOLATILITY_BAR_COUNT);
    }

    /**
     * Creates standardized returns of a price indicator.
     *
     * @param priceIndicator     positive price source
     * @param volatilityBarCount realized-volatility window (at least 2)
     * @since 0.30.2
     */
    public StandardizedReturnIndicator(Indicator<Num> priceIndicator, int volatilityBarCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (volatilityBarCount < 2) {
            throw new IllegalArgumentException("volatilityBarCount must be >= 2");
        }
        this.priceIndicator = priceIndicator;
        this.volatilityBarCount = volatilityBarCount;
        this.logReturn = new LogReturnIndicator(priceIndicator);
        this.volatility = new RealizedVolatilityIndicator(priceIndicator, volatilityBarCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num currentReturn = logReturn.getValue(index);
        Num previousVolatility = volatility.getValue(index - 1);
        if (!Num.isFinite(currentReturn) || !Num.isFinite(previousVolatility) || !previousVolatility.isPositive()) {
            return NaN.NaN;
        }
        Num standardized = currentReturn.dividedBy(previousVolatility);
        return Num.isFinite(standardized) ? standardized : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return volatility.getCountOfUnstableBars() + 1;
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

    @Override
    public String toString() {
        return getClass().getSimpleName() + " volatilityBarCount: " + volatilityBarCount;
    }
}
