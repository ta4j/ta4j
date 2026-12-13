/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.averages;

import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CMOIndicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Chande's Variable Index Dynamic Moving Average (VIDYA) Indicator
 *
 * Chande’s Variable Index Dynamic Moving Average (VIDYA) is a sophisticated
 * moving average developed by Tushar Chande. Unlike traditional moving
 * averages, VIDYA adapts to market volatility by incorporating the Chande
 * Momentum Oscillator (CMO) to dynamically adjust its smoothing factor. This
 * results in a highly responsive yet stable moving average that is particularly
 * useful in dynamic market conditions.
 *
 * <pre>
 * VIDYA = VIDYA(prev) + alpha * |CMO| / 100 * (price - VIDYA(prev))
 * alpha = 2 / (vidyaPeriod + 1)
 * </pre>
 *
 * @see <a href=
 *      "https://www.metatrader5.com/en/terminal/help/indicators/trend_indicators/vida">
 *      MetaTrader 5: Variable Index Dynamic Average</a>
 */
public class VIDYAIndicator extends RecursiveCachedIndicator<Num> {

    private final Indicator<Num> indicator; // Input price (e.g., close price)
    private final int cmoPeriod; // Lookback period for cmoPeriod
    private final int vidyaPeriod; // Lookback period for VIDYA
    private final transient CMOIndicator cmoIndicator;
    private final transient Num alpha;

    /**
     * Constructor.
     *
     * @param indicator   Input price indicator (e.g., ClosePriceIndicator).
     * @param cmoPeriod   Lookback period for the Chande Momentum Oscillator.
     * @param vidyaPeriod Lookback period for VIDYA.
     * @throws IllegalArgumentException if {@code vidyaPeriod < 1}
     */
    public VIDYAIndicator(Indicator<Num> indicator, int cmoPeriod, int vidyaPeriod) {
        super(validatedSource(indicator, vidyaPeriod));

        this.indicator = indicator;
        this.cmoPeriod = cmoPeriod;
        this.vidyaPeriod = vidyaPeriod;
        this.cmoIndicator = new CMOIndicator(indicator, cmoPeriod);
        NumFactory numFactory = getBarSeries().numFactory();
        Num factor;
        try {
            factor = numFactory.two().dividedBy(numFactory.numOf(vidyaPeriod).plus(numFactory.one()));
        } catch (ArithmeticException exception) {
            // The number context cannot represent 2 / (vidyaPeriod + 1) without rounding
            factor = NaN.NaN;
        }
        this.alpha = factor;
    }

    @Override
    protected Num calculate(int index) {
        if (index <= getBarSeries().getBeginIndex()) {
            // Initialize VIDYA with the first retained price
            return indicator.getValue(index);
        }

        Num currentPrice = indicator.getValue(index);
        if (!Num.isFinite(currentPrice) || !Num.isFinite(alpha)) {
            return NaN.NaN;
        }
        Num previousVIDYA = getValue(index - 1);
        if (!Num.isFinite(previousVIDYA)) {
            // Restart from the current price after a bar without a value, as EMA does
            return currentPrice;
        }
        try {
            // Calculate the Chande Momentum Oscillator (CMO); its division can need
            // rounding the number context does not allow too
            Num cmo = cmoIndicator.getValue(index);

            // Scale the EMA factor of the VIDYA period by the normalized |CMO|
            Num smoothingConstant = cmo.abs()
                    .dividedBy(indicator.getBarSeries().numFactory().hundred())
                    .multipliedBy(alpha);

            // Calculate VIDYA using the smoothing constant
            Num vidya = previousVIDYA.plus(smoothingConstant.multipliedBy(currentPrice.minus(previousVIDYA)));
            return Num.isFinite(vidya) ? vidya : NaN.NaN;
        } catch (ArithmeticException exception) {
            // The number context cannot represent the result without rounding
            return NaN.NaN;
        }
    }

    @Override
    public int getCountOfUnstableBars() {
        return cmoIndicator.getCountOfUnstableBars();
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " cmoPeriod: " + cmoPeriod + " vidyaPeriod: " + vidyaPeriod;
    }

    private static Indicator<Num> validatedSource(Indicator<Num> indicator, int vidyaPeriod) {
        if (vidyaPeriod < 1) {
            throw new IllegalArgumentException("vidyaPeriod must be >= 1");
        }
        return indicator;
    }
}
