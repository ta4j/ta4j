/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.CloseLocationValueIndicator;
import org.ta4j.core.indicators.helpers.RunningTotalIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Chaikin Money Flow (CMF) indicator.
 *
 * <p>
 * {@code CMF = sum(CLV * volume) / sum(volume)} over {@code barCount} bars; on
 * a series that has evicted bars, the window starts no earlier than the first
 * retained bar. A sum or quotient that is not finite, or an intermediate or
 * quotient that the active {@code MathContext} cannot represent (e.g.
 * {@code UNLIMITED}, or {@code RoundingMode.UNNECESSARY} where rounding would
 * be needed), returns {@code NaN}.
 *
 * @see <a href=
 *      "http://stockcharts.com/school/doku.php?id=chart_school:technical_indicators:chaikin_money_flow_cmf">
 *      http://stockcharts.com/school/doku.php?id=chart_school:technical_indicators:chaikin_money_flow_cmf"</a>
 * @see <a href=
 *      "http://www.fmlabs.com/reference/default.htm?url=ChaikinMoneyFlow.htm">
 *      http://www.fmlabs.com/reference/default.htm?url=ChaikinMoneyFlow.htm</a>
 */
public class ChaikinMoneyFlowIndicator extends CachedIndicator<Num> {

    private final CloseLocationValueIndicator clvIndicator;
    private final VolumeIndicator volumeIndicator;
    private final transient RunningTotalIndicator moneyFlowTotal;
    private final int barCount;

    /**
     * Constructor.
     *
     * @param series   the bar series
     * @param barCount the time frame
     */
    public ChaikinMoneyFlowIndicator(BarSeries series, int barCount) {
        super(series);
        this.barCount = barCount;
        this.clvIndicator = new CloseLocationValueIndicator(series);
        this.volumeIndicator = new VolumeIndicator(series, barCount);
        this.moneyFlowTotal = new RunningTotalIndicator(new CachedIndicator<Num>(series) {
            @Override
            protected Num calculate(int index) {
                return getMoneyFlowVolume(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return clvIndicator.getCountOfUnstableBars();
            }
        }, barCount);
    }

    @Override
    protected Num calculate(int index) {
        try {
            int beginIndex = Math.max(0, getBarSeries().getBeginIndex());
            int requestedStart = Math.max(0, index - barCount + 1);
            // evicted indices read the first retained bar, so a window reaching
            // before the retained head would count that bar several times; start
            // at the head like VolumeIndicator (below it the legacy window stays)
            int startIndex = index < beginIndex ? requestedStart : Math.max(beginIndex, requestedStart);
            Num sumOfMoneyFlowVolume;
            if (barCount > 1 && requestedStart >= beginIndex
                    && (!(getBarSeries().numFactory().zero() instanceof DecimalNum decimal)
                            || decimal.getMathContext().getPrecision() >= 16)) {
                sumOfMoneyFlowVolume = moneyFlowTotal.getValue(index);
            } else {
                sumOfMoneyFlowVolume = getBarSeries().numFactory().zero();
                for (int i = startIndex; i <= index; i++) {
                    sumOfMoneyFlowVolume = sumOfMoneyFlowVolume.plus(getMoneyFlowVolume(i));
                }
            }
            Num sumOfVolume = volumeIndicator.getValue(index);
            // a non-finite operand can turn into a finite quotient (x / Infinity == 0)
            if (!Num.isFinite(sumOfMoneyFlowVolume) || !Num.isFinite(sumOfVolume)) {
                return NaN.NaN;
            }
            Num cmf = sumOfMoneyFlowVolume.dividedBy(sumOfVolume);
            return Num.isFinite(cmf) ? cmf : NaN.NaN;
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent an intermediate or the result,
            // e.g. a non-terminating quotient under UNLIMITED or a rounded product or
            // sum under RoundingMode.UNNECESSARY
            return NaN.NaN;
        }
    }

    @Override
    public int getCountOfUnstableBars() {
        int clvUnstableBars = clvIndicator.getCountOfUnstableBars() + barCount - 1;
        return Math.max(volumeIndicator.getCountOfUnstableBars(), clvUnstableBars);
    }

    /**
     * @param index the bar index
     * @return the money flow volume for the i-th period/bar
     */
    private Num getMoneyFlowVolume(int index) {
        return clvIndicator.getValue(index).multipliedBy(getBarSeries().getBar(index).getVolume());
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }
}
