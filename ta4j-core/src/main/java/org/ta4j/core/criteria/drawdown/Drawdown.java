/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria.drawdown;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.analysis.CashFlow;
import org.ta4j.core.analysis.CommittedCapitalEquity;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.PerformanceIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Utility for scanning drawdowns on an equity curve.
 * <p>
 * The supplied curve is typically a {@link CashFlow} or {@link CumulativePnL}.
 * The scan walks through the curve, tracking peak values and the maximum
 * decline that follows. Optionally the drawdown can be expressed relative to
 * the peak or in absolute terms.
 *
 * @since 0.19
 */
public final class Drawdown {

    private Drawdown() {
    }

    /**
     * Returns the maximum <i>relative</i> drawdown amount for the given equity
     * curve. For committed capital equity, a nonempty window without a positive
     * peak has no relative drawdown and returns NaN.
     *
     * @param series        the bar series
     * @param tradingRecord the trading record (optional, may be {@code null})
     * @param curve         the equity curve to scan
     * @return the maximum drawdown amount relative to the peak
     *
     * @since 0.19
     */
    public static Num amount(BarSeries series, TradingRecord tradingRecord, Indicator<Num> curve) {
        return amount(series, tradingRecord, curve, true);
    }

    /**
     * Returns the bar length between the peak and trough where the maximum
     * <i>relative</i> drawdown occurred.
     *
     * @param series        the bar series
     * @param tradingRecord the trading record (optional, may be {@code null})
     * @param curve         the equity curve to scan
     * @return the number of bars of the maximum drawdown
     *
     * @since 0.19
     */
    public static Num length(BarSeries series, TradingRecord tradingRecord, Indicator<Num> curve) {
        return length(series, tradingRecord, curve, true);
    }

    /**
     * Returns the maximum drawdown amount for the given equity curve.
     *
     * @param series        the bar series
     * @param tradingRecord the trading record (optional, may be {@code null})
     * @param curve         the equity curve to scan
     * @param relative      {@code true} to express drawdown relative to the peak,
     *                      {@code false} for absolute terms
     * @return the maximum drawdown amount, or NaN for undefined committed-capital
     *         drawdown or undefined absolute cumulative P&L drawdown
     *
     * @since 0.19
     */
    public static Num amount(BarSeries series, TradingRecord tradingRecord, Indicator<Num> curve, boolean relative) {
        return scan(series, tradingRecord, curve, relative).amount();
    }

    /**
     * Returns the bar length between the peak and trough where the maximum drawdown
     * occurred.
     *
     * @param series        the bar series
     * @param tradingRecord the trading record (optional, may be {@code null})
     * @param curve         the equity curve to scan
     * @param relative      {@code true} to express drawdown relative to the peak,
     *                      {@code false} for absolute terms
     * @return the number of bars of the maximum drawdown, or zero if the scan
     *         returns an undefined drawdown amount
     *
     * @since 0.19
     */
    public static Num length(BarSeries series, TradingRecord tradingRecord, Indicator<Num> curve, boolean relative) {
        var numFactory = series.numFactory();
        var drawdownLength = scan(series, tradingRecord, curve, relative).length();
        return numFactory.numOf(drawdownLength);
    }

    private record Scan(Num amount, int length) {
    }

    private static Scan scan(BarSeries series, TradingRecord tradingRecord, Indicator<Num> curve, boolean relative) {
        var numFactory = series.numFactory();
        var zero = numFactory.zero();
        var peak = zero;
        var maxDrawdown = zero;
        var maxLength = 0;
        boolean committedCapital = curve instanceof CommittedCapitalEquity;
        boolean requiresPositivePeak = relative && committedCapital;
        boolean guardArithmetic = committedCapital || (!relative && curve instanceof CumulativePnL);

        int begin;
        int end;
        if (curve instanceof PerformanceIndicator performanceCurve) {
            // A performance curve's captured window is authoritative: an
            // explicitly bounded curve must not be widened from the live series
            // or record bounds, but an explicitly bounded record narrows it.
            begin = performanceCurve.getBeginIndex();
            end = performanceCurve.getEndIndex();
            if (tradingRecord != null) {
                Integer explicitStartIndex = tradingRecord.getStartIndex();
                if (explicitStartIndex != null) {
                    begin = Math.max(begin, explicitStartIndex);
                }
                Integer explicitEndIndex = tradingRecord.getEndIndex();
                if (explicitEndIndex != null) {
                    end = Math.min(end, explicitEndIndex);
                }
            }
        } else {
            begin = tradingRecord == null ? series.getBeginIndex() : tradingRecord.getStartIndex(series);
            end = tradingRecord == null ? series.getEndIndex() : tradingRecord.getEndIndex(series);
        }

        // Lengths are measured from the scanned window's start, never from a
        // live series begin that may have moved since the curve was captured.
        int peakIndex = begin;
        // An empty series reports [-1, -1]; never read a curve at a negative index.
        if (begin >= 0 && begin <= end && (curve instanceof PerformanceIndicator || !series.isEmpty())) {
            if (curve instanceof PerformanceIndicator performanceCurve) {
                // The equity entering the window is the first peak: a result realized in
                // the first slot (a trade closed on the window's first bar) is a move
                // away from it, not a new starting level. A record narrowing the window
                // starts from the slot before it.
                peak = begin == performanceCurve.getBeginIndex() ? performanceCurve.getBaselineValue()
                        : curve.getValue(begin - 1);
                peakIndex = begin - 1;
            }
            if (guardArithmetic && !Num.isFinite(peak)) {
                return new Scan(NaN.NaN, 0);
            }
            for (long i = begin; i <= end; i++) {
                int index = (int) i;
                Num value = curve.getValue(index);
                if (guardArithmetic && !Num.isFinite(value)) {
                    return new Scan(NaN.NaN, 0);
                }
                // A first slot level with the baseline is the peak itself: no move preceded it.
                if (value.isGreaterThan(peak) || (index == begin && value.isEqual(peak))) {
                    peak = value;
                    peakIndex = index;
                }
                if (requiresPositivePeak && !peak.isPositive()) {
                    continue;
                }
                Num drop;
                try {
                    drop = relative ? peak.minus(value).dividedBy(peak) : peak.minus(value);
                } catch (ArithmeticException ex) {
                    if (!guardArithmetic) {
                        throw ex;
                    }
                    return new Scan(NaN.NaN, 0);
                }
                if (guardArithmetic && !Num.isFinite(drop)) {
                    return new Scan(NaN.NaN, 0);
                }
                if (drop.isGreaterThan(maxDrawdown)) {
                    maxDrawdown = drop;
                    maxLength = index - peakIndex;
                }
            }
            if (requiresPositivePeak && !peak.isPositive()) {
                return new Scan(NaN.NaN, 0);
            }
        }

        return new Scan(maxDrawdown, maxLength);
    }

}