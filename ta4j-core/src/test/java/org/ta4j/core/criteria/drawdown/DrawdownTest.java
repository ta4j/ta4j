/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria.drawdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.Position;
import org.ta4j.core.ConstrainedSeriesSupport;
import org.ta4j.core.Indicator;
import org.ta4j.core.Trade;
import org.ta4j.core.analysis.CashFlow;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.EquityCurveMode;
import org.ta4j.core.analysis.OpenPositionHandling;
import org.ta4j.core.analysis.PerformanceIndicator;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BaseTradingRecord;
import static org.ta4j.core.TestUtils.assertNumEquals;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.analysis.cost.ZeroCostModel;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class DrawdownTest extends AbstractIndicatorTest<org.ta4j.core.Indicator<Num>, Num> {

    public DrawdownTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void noDrawdown() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4).build();
        var close = new ClosePriceIndicator(series);

        var amount = Drawdown.amount(series, null, close, true);
        var length = Drawdown.length(series, null, close, true);
        assertNumEquals(0, amount);
        assertNumEquals(0, length);
    }

    @Test
    public void defaultPerformanceBoundsOnAnEmptySeriesAreNeverRead() {
        BarSeries empty = new BaseBarSeriesBuilder().withNumFactory(numFactory).build();
        AtomicInteger reads = new AtomicInteger();
        // A third-party curve relying on the interface's default bounds reports
        // [-1, -1] for an empty series; index -1 must never be read.
        PerformanceIndicator curve = defaultBoundsCurve(empty, index -> {
            reads.incrementAndGet();
            if (index < 0) {
                throw new IndexOutOfBoundsException("index " + index);
            }
            return numFactory.one();
        });

        assertNumEquals(0, Drawdown.amount(empty, null, curve, true));
        assertNumEquals(0, Drawdown.length(empty, null, curve, false));
        assertEquals(0, reads.get());
    }

    @Test
    public void defaultPerformanceBoundsStopAtAnExplicitRecordEnd() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 8, 9, 1).build();
        var close = new ClosePriceIndicator(series);
        // A third-party curve reports the full series; the record ends at 2, so the
        // fall to 1 at index 3 lies after the analysed window.
        PerformanceIndicator curve = defaultBoundsCurve(series, close::getValue);
        var record = new BaseTradingRecord(TradeType.BUY, 0, 2, new ZeroCostModel(), new ZeroCostModel());

        assertNumEquals(0.2, Drawdown.amount(series, record, curve, true));
        assertNumEquals(2, Drawdown.amount(series, record, curve, false));
        assertNumEquals(1, Drawdown.length(series, record, curve, true));
    }

    private static PerformanceIndicator defaultBoundsCurve(BarSeries series, IntFunction<Num> values) {
        return new PerformanceIndicator() {
            @Override
            public Num getValue(int index) {
                return values.apply(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }

            @Override
            public BarSeries getBarSeries() {
                return series;
            }

            @Override
            public EquityCurveMode getEquityCurveMode() {
                return EquityCurveMode.MARK_TO_MARKET;
            }

            @Override
            public void calculatePosition(Position position, int finalIndex) {
            }
        };
    }

    @Test
    public void relativeDrawdownAndLength() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 7, 9, 5, 11).build();
        var close = new ClosePriceIndicator(series);

        var amount = Drawdown.amount(series, null, close, true);
        var length = Drawdown.length(series, null, close, true);
        assertNumEquals(0.5, amount);
        assertNumEquals(3, length);
    }

    @Test
    public void absoluteDrawdown() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 80, 120, 90).build();
        var close = new ClosePriceIndicator(series);

        var amount = Drawdown.amount(series, null, close, false);
        var length = Drawdown.length(series, null, close, false);
        assertNumEquals(30, amount);
        assertNumEquals(1, length);
    }

    @Test
    public void limitsToTradingRecordRange() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 2, 9, 3, 8).build();
        var close = new ClosePriceIndicator(series);
        var record = new BaseTradingRecord(TradeType.BUY, 2, 4, new ZeroCostModel(), new ZeroCostModel());

        var amount = Drawdown.amount(series, record, close);
        var length = Drawdown.length(series, record, close);
        assertNumEquals(0.6667, amount);
        assertNumEquals(1, length);
    }

    @Test
    public void scanStopsAtTerminalEndIndexWithoutWraparound() {
        BarSeries series = ConstrainedSeriesSupport.terminalOneBarSeries("terminal", numFactory, 100d);
        var record = new BaseTradingRecord(Trade.buyAt(Integer.MAX_VALUE, series),
                Trade.sellAt(Integer.MAX_VALUE, series));
        CashFlow curve = new CashFlow(series, record);
        int begin = series.getBeginIndex();
        int end = record.getEndIndex(series);
        Indicator<Num> guardedCurve = new Indicator<>() {
            @Override
            public Num getValue(int index) {
                if (index < begin || index > end) {
                    throw new AssertionError("scan queried out-of-range index " + index);
                }
                return curve.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return curve.getCountOfUnstableBars();
            }

            @Override
            public BarSeries getBarSeries() {
                return curve.getBarSeries();
            }
        };

        Num amount = Drawdown.amount(series, record, guardedCurve, true);

        assertNumEquals(0, amount);
    }

    @Test
    public void ignoresAnExitAfterTheWindow() {
        // Entry 100, window close 110, exit after the window at 55: the window
        // never saw the fall, so there is no drawdown.
        BarSeries series = ConstrainedSeriesSupport.trailingConstrainedSeries("drawdown-trailing-exit", numFactory, 1,
                100d, 110d, 55d);
        var record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(2, series));

        assertNumEquals(0, Drawdown.amount(series, record, new CashFlow(series, record)));
        assertNumEquals(0, Drawdown.amount(series, record, new CumulativePnL(series, record), false));
    }

    @Test
    public void cashFlowHonorsExplicitTradingRecordStart() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100d, 100d, 100d, 50d)
                .build();
        var record = new BaseTradingRecord(TradeType.BUY, 2, 3, new ZeroCostModel(), new ZeroCostModel());
        record.operate(Trade.buyAt(2, series));
        record.operate(Trade.sellAt(3, series));
        CashFlow cashFlow = new CashFlow(series, record);

        assertNumEquals(1, Drawdown.length(series, record, cashFlow));
    }

    @Test
    public void absoluteLengthWithoutNewPeakIsMeasuredFromTheScannedWindowStart() {
        // The P&L curve starts at zero at the record start and only falls, so
        // the initial peak is never replaced: the length must count from the
        // record start, not from the series begin two bars earlier.
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100d, 100d, 100d, 80d, 50d)
                .build();
        var record = new BaseTradingRecord(TradeType.BUY, 2, 4, new ZeroCostModel(), new ZeroCostModel());
        record.operate(Trade.buyAt(2, series));
        record.operate(Trade.sellAt(4, series));
        CumulativePnL pnl = new CumulativePnL(series, record);

        assertNumEquals(50, Drawdown.amount(series, record, pnl, false));
        assertNumEquals(2, Drawdown.length(series, record, pnl, false));
    }

    @Test
    void absolutePnLScanRejectsUndefinedEnteringBaseline() {
        BarSeries series = exactSeries(23, 10);
        Num price = series.numFactory().numOf(10);
        Num amount = series.numFactory().numOf(9);
        BaseTradingRecord fullRecord = new BaseTradingRecord(Trade.buyAt(0, price, amount),
                Trade.sellAt(1, price, amount));
        CumulativePnL pnl = new CumulativePnL(series, fullRecord);
        BaseTradingRecord lastBarOnly = new BaseTradingRecord(TradeType.BUY, 1, 1, new ZeroCostModel(),
                new ZeroCostModel());

        assertTrue(pnl.getValue(0).isNaN());
        assertNumEquals(0, pnl.getValue(1));
        assertTrue(Drawdown.amount(series, lastBarOnly, pnl, false).isNaN());
        assertNumEquals(0, Drawdown.length(series, lastBarOnly, pnl, false));
    }

    @Test
    void absolutePnLScanRejectsUnrepresentableDropBetweenFiniteValues() {
        BarSeries series = exactSeries(190, 1);
        Num price = series.numFactory().numOf(100);
        Num amount = series.numFactory().one();
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, price, amount),
                Trade.sellAt(1, series.numFactory().one(), amount));
        CumulativePnL pnl = new CumulativePnL(series, record);

        assertNumEquals(90, pnl.getValue(0));
        assertNumEquals(-99, pnl.getValue(1));
        assertTrue(Drawdown.amount(series, record, pnl, false).isNaN());
        assertNumEquals(0, Drawdown.length(series, record, pnl, false));
    }

    private static BarSeries exactSeries(double... closes) {
        return new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY)))
                .withData(closes)
                .build();
    }

    @Test
    public void capturedCashFlowBoundsSurviveSeriesPruning() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 110d, 55d).build();
        var record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(2, series));
        CashFlow cashFlow = new CashFlow(series, record);
        series.setMaximumBarCount(2);

        assertNumEquals(0.5, Drawdown.amount(series, record, cashFlow));
    }

    @Test
    public void drawdownScansMatchFreshSeriesAcrossWindowShapesAndOpenHandling() {
        for (ConstrainedSeriesSupport.CriterionWindowFixture fixture : ConstrainedSeriesSupport
                .criterionWindowFixtures(numFactory)) {
            for (EquityCurveMode mode : EquityCurveMode.values()) {
                for (OpenPositionHandling handling : OpenPositionHandling.values()) {
                    PerformanceIndicator actualCashFlow = new CashFlow(fixture.series(), fixture.tradingRecord(), mode,
                            handling);
                    PerformanceIndicator expectedCashFlow = new CashFlow(fixture.equivalentSeries(),
                            fixture.equivalentRecord(mode), mode, handling);
                    PerformanceIndicator actualPnl = new CumulativePnL(fixture.series(), fixture.tradingRecord(), mode,
                            handling);
                    PerformanceIndicator expectedPnl = new CumulativePnL(fixture.equivalentSeries(),
                            fixture.equivalentRecord(mode), mode, handling);
                    PerformanceIndicator[] actualCurves = { actualCashFlow, actualPnl };
                    PerformanceIndicator[] expectedCurves = { expectedCashFlow, expectedPnl };
                    for (int curveIndex = 0; curveIndex < actualCurves.length; curveIndex++) {
                        for (boolean relative : new boolean[] { true, false }) {
                            String scenario = fixture.name() + ": " + mode + "/" + handling + "/curve=" + curveIndex
                                    + "/relative=" + relative;
                            Num actualAmount = Drawdown.amount(fixture.series(), fixture.tradingRecord(),
                                    actualCurves[curveIndex], relative);
                            Num expectedAmount = Drawdown.amount(fixture.equivalentSeries(),
                                    fixture.equivalentRecord(mode), expectedCurves[curveIndex], relative);
                            assertEquals(expectedAmount.doubleValue(), actualAmount.doubleValue(), 1e-10,
                                    scenario + "/amount");
                            Num actualLength = Drawdown.length(fixture.series(), fixture.tradingRecord(),
                                    actualCurves[curveIndex], relative);
                            Num expectedLength = Drawdown.length(fixture.equivalentSeries(),
                                    fixture.equivalentRecord(mode), expectedCurves[curveIndex], relative);
                            assertEquals(expectedLength.doubleValue(), actualLength.doubleValue(), 1e-10,
                                    scenario + "/length");
                        }
                    }
                }
            }
        }
    }
}