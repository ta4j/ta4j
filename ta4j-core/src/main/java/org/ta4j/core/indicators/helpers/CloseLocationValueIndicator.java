/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Close Location Value (CLV) indicator.
 *
 * <p>
 * {@code CLV = ((close - low) - (high - close)) / (high - low)}, from
 * {@code -1} (close at the low) to {@code 1} (close at the high). A bar without
 * range ({@code high == low}) returns {@code 0}: its close sits neither above
 * nor below the midpoint, so the bar adds no money flow to
 * {@link org.ta4j.core.indicators.volume.AccumulationDistributionIndicator} and
 * {@link org.ta4j.core.indicators.volume.ChaikinMoneyFlowIndicator}, as in
 * TA-Lib's {@code AD}. Undefined or infinite prices return {@code NaN}, as does
 * a result that overflows or an intermediate or quotient the active
 * {@code MathContext} cannot represent (e.g. {@code UNLIMITED}, or
 * {@code RoundingMode.UNNECESSARY} where rounding would be needed).
 *
 * @see <a href="http://www.investopedia.com/terms/c/close_location_value.asp">
 *      http://www.investopedia.com/terms/c/close_location_value.asp</a>
 */
public class CloseLocationValueIndicator extends CachedIndicator<Num> {

    /**
     * Constructor.
     *
     * @param series the bar series
     */
    public CloseLocationValueIndicator(BarSeries series) {
        super(series);
    }

    @Override
    protected Num calculate(int index) {
        final Bar bar = getBarSeries().getBar(index);
        final Num low = bar.getLowPrice();
        final Num high = bar.getHighPrice();
        final Num close = bar.getClosePrice();

        // Num.isFinite also catches raw Double NaN / infinity of DoubleNum, whose
        // isNaN() is false
        if (!Num.isFinite(high) || !Num.isFinite(low) || !Num.isFinite(close)) {
            return NaN.NaN;
        }
        try {
            final Num diffHighLow = high.minus(low);
            if (!Num.isFinite(diffHighLow)) {
                return NaN.NaN;
            }
            if (diffHighLow.isZero()) {
                return getBarSeries().numFactory().zero();
            }
            final Num clv = ((close.minus(low)).minus(high.minus(close))).dividedBy(diffHighLow);
            return Num.isFinite(clv) ? clv : NaN.NaN;
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent an intermediate or the result,
            // e.g. a non-terminating quotient under UNLIMITED or a rounded difference
            // under RoundingMode.UNNECESSARY
            return NaN.NaN;
        }
    }

    /** @return {@code 0} */
    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }
}
