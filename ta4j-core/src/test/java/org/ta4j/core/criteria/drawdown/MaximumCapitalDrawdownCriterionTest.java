/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria.drawdown;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Trade;
import org.ta4j.core.analysis.AnalysisContext;
import org.ta4j.core.analysis.AnalysisWindow;
import org.ta4j.core.analysis.CommittedCapitalEquity;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.EquityCurveMode;
import org.ta4j.core.analysis.OpenPositionHandling;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;

class MaximumCapitalDrawdownCriterionTest {

    @Test
    void capitalUnrepresentableInTheSeriesIsUndefinedForRecordAndPosition() {
        BarSeries series = exactSeries(2, 10, 9);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        MaximumCapitalDrawdownCriterion criterion = new MaximumCapitalDrawdownCriterion(108);

        assertTrue(criterion.calculate(series, record).isNaN());
        assertTrue(criterion.calculate(series, record.getPositions().getFirst()).isNaN());
        assertNumEquals(0.01, new MaximumCapitalDrawdownCriterion(100).calculate(series, record));

        BarSeries higherPrecision = exactSeries(3, 10, 10);
        BaseTradingRecord flat = new BaseTradingRecord(Trade.buyAt(0, higherPrecision),
                Trade.sellAt(1, higherPrecision));
        assertNumEquals(0, criterion.calculate(higherPrecision, flat));
    }

    @Test
    void emptyWindowsStayZeroEvenWhenCapitalCannotBeRepresented() {
        MaximumCapitalDrawdownCriterion criterion = new MaximumCapitalDrawdownCriterion(108);
        assertNumEquals(0, criterion.calculate(exactSeries(2), new BaseTradingRecord()));

        BarSeries series = exactSeries(2, 10, 9);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        AnalysisWindow outsideSeries = AnalysisWindow.barRange(3, 4);
        AnalysisContext clamp = AnalysisContext.defaults()
                .withMissingHistoryPolicy(AnalysisContext.MissingHistoryPolicy.CLAMP);
        assertNumEquals(0, criterion.calculate(series, record, outsideSeries, clamp));
        assertThrows(IllegalArgumentException.class, () -> criterion.calculate(series, record, outsideSeries));
    }

    @Test
    void anOpenOnlyRecordStillEvaluatesEquity() {
        BarSeries series = exactSeries(2, 10, 9);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series));

        assertTrue(new MaximumCapitalDrawdownCriterion(108).calculate(series, record).isNaN());
        assertNumEquals(0.01, new MaximumCapitalDrawdownCriterion(100).calculate(series, record));
    }

    @Test
    void directEquityConstructionKeepsEagerConversion() {
        BarSeries series = exactSeries(2, 10, 9);
        assertThrows(ArithmeticException.class, () -> new CommittedCapitalEquity(series, new BaseTradingRecord(), 108,
                EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET));
    }

    @Test
    void capitalOutsideTheSeriesNumericRangeIsUndefined() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(10, 9)
                .build();
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));

        assertTrue(new MaximumCapitalDrawdownCriterion(new BigDecimal("1e400")).calculate(series, record).isNaN());
        assertTrue(new MaximumCapitalDrawdownCriterion(new BigDecimal("1e-400")).calculate(series, record).isNaN());
    }

    @Test
    void failuresOutsideCapitalConversionAreNotSwallowed() {
        BarSeries series = exactSeries(2, 10, 9);
        ArithmeticException failure = new ArithmeticException("not a capital conversion");
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series)) {
            @Override
            public Integer getStartIndex() {
                throw failure;
            }
        };

        assertSame(failure, assertThrows(ArithmeticException.class,
                () -> new MaximumCapitalDrawdownCriterion(108).calculate(series, record)));
    }

    @Test
    void undefinedEntryMarkDoesNotHideTheExitEquity() {
        BarSeries series = exactSeries(2, 23, 10);
        Num fillPrice = series.numFactory().numOf(10);
        Num amount = series.numFactory().numOf(9);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, fillPrice, amount),
                Trade.sellAt(1, fillPrice, amount));
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 100, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);

        assertTrue(equity.getValue(0).isNaN());
        assertNumEquals(100, equity.getValue(1));
        assertTrue(new MaximumCapitalDrawdownCriterion(100).calculate(series, record).isNaN());
        assertNumEquals(0,
                new MaximumCapitalDrawdownCriterion(100, EquityCurveMode.REALIZED, OpenPositionHandling.IGNORE)
                        .calculate(series, record));
    }

    @Test
    void terminalOpenMarkHasTheSameArithmeticContractAsAnInterimMark() {
        for (BarSeries series : new BarSeries[] { exactSeries(2, 10, 23), exactSeries(2, 10, 23, 11) }) {
            Num fill = series.numFactory().numOf(10);
            Num amount = series.numFactory().numOf(9);
            BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, fill, amount));
            CumulativePnL pnl = new CumulativePnL(series, record);
            CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 90,
                    EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET);
            assertNumEquals(0, pnl.getValue(0));
            assertTrue(pnl.getValue(1).isNaN());
            assertNumEquals(90, equity.getValue(0));
            assertTrue(equity.getValue(1).isNaN());
            assertTrue(new MaximumCapitalDrawdownCriterion(90).calculate(series, record).isNaN());
            if (series.getEndIndex() == 2) {
                assertNumEquals(9, pnl.getValue(2));
                assertNumEquals(99, equity.getValue(2));
            }
        }
    }

    private static BarSeries exactSeries(int precision, double... prices) {
        return new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(precision, RoundingMode.UNNECESSARY)))
                .withData(prices)
                .build();
    }
}
