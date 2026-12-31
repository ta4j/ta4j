/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.ta4j.core.TestUtils.assertNumEquals;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.TradeFill;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.analysis.cost.CostModel;
import org.ta4j.core.analysis.cost.LinearBorrowingCostModel;
import org.ta4j.core.analysis.cost.LinearTransactionCostModel;
import org.ta4j.core.analysis.cost.ZeroCostModel;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class PerformanceIndicatorTest extends AbstractIndicatorTest<PerformanceIndicator, Num> {

    public PerformanceIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void recalculationWithEmptyRecordKeepsValuesStable() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1d, 2d).build();
        var tradingRecord = new BaseTradingRecord();

        var cashFlow = new CashFlow(series, tradingRecord);
        assertUnchanged(cashFlow, tradingRecord, series.getEndIndex(), numFactory.one());

        var cumulativePnL = new CumulativePnL(series, tradingRecord);
        assertUnchanged(cumulativePnL, tradingRecord, series.getEndIndex(), numFactory.zero());

        var returnsIndicator = new Returns(series, tradingRecord);
        assertUnchanged(returnsIndicator, tradingRecord, series.getEndIndex(),
                returnsIndicator.getValue(series.getEndIndex()));
    }

    @Test
    public void calculatePositionWithoutEntryLeavesCurvesUnchanged() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 101d, 102d).build();
        List<Function<TradingRecord, PerformanceIndicator>> curves = List.of(record -> new CashFlow(series, record),
                record -> new CumulativePnL(series, record), record -> new Returns(series, record));
        Num[] expected = { numFactory.one(), numFactory.zero(), numFactory.one() };
        for (int c = 0; c < curves.size(); c++) {
            List<Supplier<Position>> positions = List.of(Position::new,
                    () -> new BaseTradingRecord().getCurrentPosition());
            for (Supplier<Position> position : positions) {
                PerformanceIndicator curve = curves.get(c).apply(new BaseTradingRecord());
                Num[] before = { curve.getValue(0), curve.getValue(1), curve.getValue(2) };

                curve.calculatePosition(position.get(), 2);

                for (int i = 0; i <= 2; i++) {
                    assertNumEquals(before[i], curve.getValue(i));
                }
                assertNumEquals(expected[c], curve.getValue(2));
            }
        }
    }

    @Test
    public void determineEndIndexUsesExitIndexWhenClosed() {
        var position = new Position();
        position.operate(0);
        position.operate(5);

        var result = testIndicator().determineEndIndex(position, 10, 20);
        assertEquals(5, result);
    }

    @Test
    public void determineEndIndexUsesFinalIndexBeforeExit() {
        var position = new Position();
        position.operate(0);
        position.operate(10);

        var result = testIndicator().determineEndIndex(position, 8, 20);
        assertEquals(8, result);
    }

    @Test
    public void determineEndIndexForOpenPositionClampsToMax() {
        var position = new Position();
        position.operate(0);

        var result = testIndicator().determineEndIndex(position, 15, 12);
        assertEquals(12, result);
    }

    @Test
    public void determineEndIndexForClosedPositionClampsToMax() {
        var position = new Position();
        position.operate(0);
        position.operate(15);

        var result = testIndicator().determineEndIndex(position, 20, 10);
        assertEquals(10, result);
    }

    @Test
    public void addCostSubtractsHoldingCostForLongTrades() {
        var raw = numFactory.hundred();
        var cost = numFactory.numOf(1.5);

        var result = testIndicator().addCost(raw, cost, true);
        assertNumEquals("98.5", result);
    }

    @Test
    public void addCostAddsHoldingCostForShortTrades() {
        var raw = numFactory.hundred();
        var cost = numFactory.numOf(1.5);

        var result = testIndicator().addCost(raw, cost, false);
        assertNumEquals("101.5", result);
    }

    @Test
    public void markToMarketSkipsFutureOpenPositions() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(1d, 2d, 3d, 4d, 5d, 6d, 7d, 8d, 9d, 10d, 11d)
                .build();
        var tradingRecord = new BaseTradingRecord();
        tradingRecord.enter(10, numFactory.one(), numFactory.one());

        var calls = new AtomicInteger();
        var indicator = new PerformanceIndicator() {
            @Override
            public Num getValue(int index) {
                return numFactory.zero();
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
                calls.incrementAndGet();
            }
        };

        indicator.calculate(tradingRecord, 5, OpenPositionHandling.MARK_TO_MARKET);

        assertEquals(0, calls.get());
    }

    @Test
    public void calculatePositionChargesHoldingCostsPerExitFill() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100d, 100d, 100d, 100d, 100d)
                .build();
        Position position = positionWithTwoExitFills(2, 100, new ZeroCostModel());

        CumulativePnL pnl = new CumulativePnL(series, new BaseTradingRecord());
        CashFlow cashFlow = new CashFlow(series, new BaseTradingRecord());
        pnl.calculatePosition(position, 4);
        cashFlow.calculatePosition(position, 4);

        double[] expectedPnl = { 0, -2, -4, -5, -6 };
        double[] expectedCashFlow = { 1, 0.9801, 0.9604, 0.9506, 0.9408 };
        for (int i = 0; i <= 4; i++) {
            assertNumEquals(numFactory.numOf(expectedPnl[i]), pnl.getValue(i), 1e-9);
            assertNumEquals(numFactory.numOf(expectedCashFlow[i]), cashFlow.getValue(i), 1e-9);
        }
    }

    @Test
    public void calculatePositionMatchesConstructorForSeveralExitFills() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100d, 105d, 100d, 108d, 110d)
                .build();
        // Two units are sold: an entry of three leaves one open.
        for (int entryAmount : new int[] { 2, 3 }) {
            Position position = positionWithTwoExitFills(entryAmount, 110, new LinearTransactionCostModel(0.01));
            for (EquityCurveMode mode : EquityCurveMode.values()) {
                assertMatchesConstructor(new CumulativePnL(series, position, mode),
                        new CumulativePnL(series, new BaseTradingRecord(), mode), position);
                assertMatchesConstructor(new CashFlow(series, position, mode),
                        new CashFlow(series, new BaseTradingRecord(), mode), position);
                assertMatchesConstructor(new Returns(series, position, mode),
                        new Returns(series, new BaseTradingRecord(), mode), position);
            }
        }
    }

    @Test
    public void calculatePositionMatchesConstructorForSeveralEntryFills() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100d, 100d, 200d, 200d, 200d)
                .build();
        Trade entry = Trade.fromFills(TradeType.BUY, List.of(new TradeFill(0, numFactory.hundred(), numFactory.one()),
                new TradeFill(2, numFactory.numOf(200), numFactory.one())));
        Trade exit = Trade.fromFills(TradeType.SELL,
                List.of(new TradeFill(4, numFactory.numOf(200), numFactory.two())));
        Position closed = new Position(entry, exit);
        Position open = new Position(entry, closed.getTransactionCostModel(), closed.getHoldingCostModel());

        for (Position position : List.of(closed, open)) {
            assertMatchesConstructor(new CumulativePnL(series, position),
                    new CumulativePnL(series, new BaseTradingRecord()), position);
            assertMatchesConstructor(new CashFlow(series, position), new CashFlow(series, new BaseTradingRecord()),
                    position);
            assertMatchesConstructor(new Returns(series, position), new Returns(series, new BaseTradingRecord()),
                    position);
        }
    }

    private void assertMatchesConstructor(PerformanceIndicator expected, PerformanceIndicator actual,
            Position position) {
        actual.calculatePosition(position, 4);
        for (int i = 0; i <= 4; i++) {
            assertNumEquals(expected.getValue(i), actual.getValue(i));
        }
    }

    /** Buys at index 0, then sells one unit at index 2 and another at index 4. */
    private Position positionWithTwoExitFills(int entryAmount, int lastPrice, CostModel transactionCosts) {
        Trade entry = Trade.fromFills(TradeType.BUY,
                List.of(new TradeFill(0, numFactory.hundred(), numFactory.numOf(entryAmount))), transactionCosts);
        Trade exit = Trade.fromFills(TradeType.SELL, List.of(new TradeFill(2, numFactory.hundred(), numFactory.one()),
                new TradeFill(4, numFactory.numOf(lastPrice), numFactory.one())), transactionCosts);
        CostModel holdingCosts = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.LONG_ONLY);
        return new Position(entry, exit, transactionCosts, holdingCosts);
    }

    private void assertUnchanged(PerformanceIndicator indicator, TradingRecord tradingRecord, int finalIndex,
            Num expectedValue) {
        indicator.calculate(tradingRecord, finalIndex, OpenPositionHandling.MARK_TO_MARKET);
        assertNumEquals(expectedValue, indicator.getValue(finalIndex));
    }

    private PerformanceIndicator testIndicator() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1d).build();
        return new PerformanceIndicator() {
            @Override
            public Num getValue(int index) {
                return numFactory.zero();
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
                // no-op for testing default helpers
            }
        };
    }
}
