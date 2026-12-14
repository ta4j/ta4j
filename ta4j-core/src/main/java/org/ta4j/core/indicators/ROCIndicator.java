/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.ta4j.core.Indicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Rate of change (ROCIndicator) indicator (also called "Momentum").
 *
 * <p>
 * The ROCIndicator calculation compares the current value with the value "n"
 * periods ago.
 *
 * @see <a href=
 *      "https://www.investopedia.com/terms/p/pricerateofchange.asp">https://www.investopedia.com/terms/p/pricerateofchange.asp</a>
 */
public class ROCIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> indicator;
    private final int barCount;

    /**
     * Constructor.
     *
     * @param indicator the indicator
     * @param barCount  the time frame (must not be negative)
     * @throws IllegalArgumentException if {@code barCount} is negative
     */
    public ROCIndicator(Indicator<Num> indicator, int barCount) {
        super(validatedSource(indicator, barCount));
        this.indicator = indicator;
        this.barCount = barCount;
    }

    private static Indicator<Num> validatedSource(Indicator<Num> indicator, int barCount) {
        // a negative lookback would compare each bar with a later one
        if (barCount < 0) {
            throw new IllegalArgumentException("barCount must not be negative");
        }
        return indicator;
    }

    @Override
    protected Num calculate(int index) {
        int nIndex = Math.max(index - barCount, 0);
        Num nPeriodsAgoValue = indicator.getValue(nIndex);
        Num currentValue = indicator.getValue(index);
        try {
            Num roc = currentValue.minus(nPeriodsAgoValue)
                    .dividedBy(nPeriodsAgoValue)
                    .multipliedBy(getBarSeries().numFactory().hundred());
            return Num.isFinite(roc) ? roc : NaN.NaN;
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent the change or the ratio,
            // e.g. a non-terminating quotient with unlimited precision
            return NaN.NaN;
        }
    }

    @Override
    public int getCountOfUnstableBars() {
        return indicator.getCountOfUnstableBars() + barCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }
}
