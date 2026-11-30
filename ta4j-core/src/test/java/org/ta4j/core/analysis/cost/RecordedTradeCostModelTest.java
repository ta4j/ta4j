/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.ta4j.core.ExecutionSide;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.TradeFill;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class RecordedTradeCostModelTest {

    @Test
    public void recordedCostSpotRideAlongExcludesFutureEntryFillFees() {
        NumFactory factory = DoubleNumFactory.getInstance();
        TradeFill first = new TradeFill(2, null, factory.hundred(), factory.one(), factory.one(), ExecutionSide.BUY,
                null, null);
        TradeFill second = new TradeFill(8, null, factory.hundred(), factory.one(), factory.one(), ExecutionSide.BUY,
                null, null);
        Trade entry = Trade.fromFills(Trade.TradeType.BUY, List.of(first, second), RecordedTradeCostModel.INSTANCE);
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertNumEquals(DoubleNum.valueOf(0), position.getPositionCost(1));
        assertNumEquals(DoubleNum.valueOf(1), position.getPositionCost(5));
        assertNumEquals(DoubleNum.valueOf(2), position.getPositionCost(8));
    }

    @Test
    public void recordedCostSpotRideAlongIgnoresUnknownFutureEntryFillFee() {
        NumFactory factory = DoubleNumFactory.getInstance();
        TradeFill first = new TradeFill(2, null, factory.hundred(), factory.one(), factory.one(), ExecutionSide.BUY,
                null, null);
        TradeFill second = new TradeFill(8, null, factory.hundred(), factory.one(), NaN.NaN, ExecutionSide.BUY, null,
                null);
        Trade entry = Trade.fromFills(Trade.TradeType.BUY, List.of(first, second), RecordedTradeCostModel.INSTANCE);
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertNumEquals(DoubleNum.valueOf(0), position.getPositionCost(1));
        assertNumEquals(DoubleNum.valueOf(1), position.getPositionCost(5));
        assertTrue(position.getPositionCost(8).isNaN());
    }

    @Test
    public void recordedCostKeepsKnownFeeWhenEntryPriceIsUnavailable() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Trade entry = new Trade() {
            @Override
            public Trade.TradeType getType() {
                return Trade.TradeType.BUY;
            }

            @Override
            public int getIndex() {
                return 2;
            }

            @Override
            public Num getPricePerAsset() {
                return NaN.NaN;
            }

            @Override
            public Num getNetPrice() {
                return NaN.NaN;
            }

            @Override
            public Num getAmount() {
                return factory.one();
            }

            @Override
            public Num getCost() {
                return factory.one();
            }

            @Override
            public CostModel getCostModel() {
                return RecordedTradeCostModel.INSTANCE;
            }
        };
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertNumEquals(DoubleNum.valueOf(0), RecordedTradeCostModel.INSTANCE.calculate(position, 1));
        assertNumEquals(DoubleNum.valueOf(1), RecordedTradeCostModel.INSTANCE.calculate(position, 2));
    }

    @ParameterizedTest
    @MethodSource("factoriesAndSides")
    void partialExitRecognizesFeesAtTheirOwnFillIndex(NumFactory factory, TradeType entryType) {
        Position position = splitExit(factory, entryType, factory.one());

        assertCost(factory.zero(), position, 1);
        assertCost(factory.one(), position, 2);
        assertCost(factory.one(), position, 7);
        assertCost(factory.two(), position, 8);
        assertCost(factory.two(), position, 10);
        assertCost(factory.two(), position, 11);
        assertCost(factory.three(), position, 12);
        assertCost(factory.three(), position, 13);
        assertNumEquals(factory.three(), RecordedTradeCostModel.INSTANCE.calculate(position));
        assertNumEquals(factory.three(), position.getPositionCost());
    }

    @ParameterizedTest
    @MethodSource("factoriesAndSides")
    void changingFutureExitFeeDoesNotChangeVisibleCost(NumFactory factory, TradeType entryType) {
        Position original = splitExit(factory, entryType, factory.one());
        Position changed = splitExit(factory, entryType, factory.numOf(7));

        assertCost(factory.two(), original, 10);
        assertCost(factory.two(), changed, 10);
        assertCost(factory.three(), original, 12);
        assertCost(factory.numOf(9), changed, 12);
        assertNumEquals(factory.numOf(9), RecordedTradeCostModel.INSTANCE.calculate(changed));
        assertNumEquals(factory.numOf(9), changed.getPositionCost());
    }

    @ParameterizedTest
    @MethodSource("factoriesAndSides")
    void unknownExitFeeOnlyAffectsCostWhenVisible(NumFactory factory, TradeType entryType) {
        Position position = splitExit(factory, entryType, NaN.NaN);

        assertCost(factory.zero(), position, 1);
        assertCost(factory.one(), position, 7);
        assertCost(factory.two(), position, 8);
        assertCost(factory.two(), position, 10);
        assertCost(factory.two(), position, 11);
        assertUnknownCost(position, 12);
        assertUnknownCost(position, 13);
        assertTrue(RecordedTradeCostModel.INSTANCE.calculate(position).isNaN());
        assertTrue(position.getPositionCost().isNaN());
    }

    @ParameterizedTest
    @MethodSource("factoriesAndSides")
    void visibleUnknownExitFeePropagatesWhileLaterFillsRemain(NumFactory factory, TradeType entryType) {
        TradeType exitType = entryType.complementType();
        Trade entry = Trade.fromFills(entryType, List.of(fill(factory, entryType, 2, factory.three(), factory.one())),
                RecordedTradeCostModel.INSTANCE);
        Trade exit = Trade.fromFills(exitType,
                List.of(fill(factory, exitType, 8, factory.one(), factory.one()),
                        fill(factory, exitType, 12, factory.one(), NaN.NaN),
                        fill(factory, exitType, 16, factory.one(), factory.one())),
                RecordedTradeCostModel.INSTANCE);
        Position position = new Position(entry, exit, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertCost(factory.two(), position, 10);
        assertUnknownCost(position, 12);
        assertUnknownCost(position, 14);
        assertUnknownCost(position, 16);
        assertTrue(RecordedTradeCostModel.INSTANCE.calculate(position).isNaN());
        assertTrue(position.getPositionCost().isNaN());
    }

    @ParameterizedTest
    @MethodSource("factoriesAndSides")
    void singleFillAndSameIndexExitsRetainFullRecordedCost(NumFactory factory, TradeType entryType) {
        TradeType exitType = entryType.complementType();
        Trade entry = Trade.fromFills(entryType, List.of(fill(factory, entryType, 2, factory.two(), factory.one())),
                RecordedTradeCostModel.INSTANCE);
        Trade singleExit = Trade.fromFills(exitType, List.of(fill(factory, exitType, 8, factory.two(), factory.two())),
                RecordedTradeCostModel.INSTANCE);
        Trade sameIndexExit = Trade
                .fromFills(exitType,
                        List.of(fill(factory, exitType, 8, factory.one(), factory.one()),
                                fill(factory, exitType, 8, factory.one(), factory.one())),
                        RecordedTradeCostModel.INSTANCE);

        for (Trade exit : List.of(singleExit, sameIndexExit)) {
            Position position = new Position(entry, exit, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());
            assertCost(factory.one(), position, 7);
            assertCost(factory.three(), position, 8);
            assertCost(factory.three(), position, 12);
            assertNumEquals(factory.three(), RecordedTradeCostModel.INSTANCE.calculate(position));
            assertNumEquals(factory.three(), position.getPositionCost());
        }
    }

    @ParameterizedTest
    @EnumSource(TradeType.class)
    void unlimitedPrecisionFullWindowAvoidsModeledFeeAllocation(TradeType entryType) {
        NumFactory factory = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        CostModel fixedCost = new FixedTransactionCostModel(1);
        Trade entry = Trade.fromFills(entryType, List.of(new TradeFill(2, factory.hundred(), factory.one()),
                new TradeFill(8, factory.numOf(200), factory.one())), fixedCost);
        Position open = new Position(entry, fixedCost, new ZeroCostModel());

        assertNumEquals(factory.one(), entry.getCost());
        assertNumEquals(factory.zero(), RecordedTradeCostModel.INSTANCE.calculate(open, 1));
        assertNumEquals(factory.zero(), RecordedTradeCostModel.INSTANCE.calculate(open, 5));
        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(open, 8));
        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(open, 10));
        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(open));

        Trade exit = Trade.fromFills(entryType.complementType(),
                List.of(new TradeFill(12, factory.hundred(), factory.one()),
                        new TradeFill(16, factory.numOf(200), factory.one())),
                fixedCost);
        Position closed = new Position(entry, exit, fixedCost, new ZeroCostModel());

        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(closed, 10));
        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(closed, 12));
        assertNumEquals(factory.two(), RecordedTradeCostModel.INSTANCE.calculate(closed, 16));
        assertNumEquals(factory.two(), RecordedTradeCostModel.INSTANCE.calculate(closed, 18));
        assertNumEquals(factory.two(), RecordedTradeCostModel.INSTANCE.calculate(closed));
    }

    @Test
    void appendingFutureFillPreservesHistoricalCost() {
        NumFactory execution = DecimalNumFactory.getInstance(new MathContext(16, RoundingMode.HALF_UP));
        NumFactory fees = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.HALF_UP));
        RecordedTradeCostModel model = RecordedTradeCostModel.INSTANCE;
        TradeFill first = fill(execution, TradeType.BUY, 2, execution.one(), fees.hundred());
        TradeFill second = fill(execution, TradeType.BUY, 4, execution.one(), fees.one());
        Trade prefix = Trade.fromFills(TradeType.BUY, List.of(first, second), model);
        Trade extended = Trade.fromFills(TradeType.BUY,
                List.of(first, second, fill(execution, TradeType.BUY, 8, execution.one(), fees.zero())), model);
        Position prefixPosition = new Position(prefix, model, new ZeroCostModel());
        Position extendedPosition = new Position(extended, model, new ZeroCostModel());

        assertCost(execution.numOf(101), prefixPosition, 4);
        assertCost(execution.numOf(101), extendedPosition, 4);
        assertCost(execution.numOf(101), extendedPosition, 8);
        assertNumEquals(extended.getCost(), model.calculate(extendedPosition, 8));
    }

    @Test
    void visibleExecutionPrecisionDeterminesHistoricalCost() {
        NumFactory low = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.HALF_UP));
        NumFactory high = DecimalNumFactory.getInstance(new MathContext(16, RoundingMode.HALF_UP));
        RecordedTradeCostModel model = RecordedTradeCostModel.INSTANCE;
        TradeFill first = fill(low, TradeType.BUY, 2, low.one(), low.hundred());
        TradeFill second = fill(low, TradeType.BUY, 4, low.one(), low.one());
        TradeFill future = fill(high, TradeType.BUY, 8, high.one(), low.zero());
        Trade lowPrefix = Trade.fromFills(TradeType.BUY, List.of(first, second), model);
        Trade highFuture = Trade.fromFills(TradeType.BUY, List.of(first, second, future), model);
        assertNumEquals(low.hundred(), lowPrefix.getCost());
        Position highFuturePosition = new Position(highFuture, model, new ZeroCostModel());
        assertCost(lowPrefix.getCost(), highFuturePosition, 4);
        assertCost(high.numOf(101), highFuturePosition, 8);

        for (TradeFill highPrecisionSecond : List.of(fill(high, TradeType.BUY, 4, low.one(), low.one()),
                fill(low, TradeType.BUY, 4, high.one(), low.one()))) {
            Trade prefix = Trade.fromFills(TradeType.BUY, List.of(first, highPrecisionSecond), model);
            Trade extended = Trade.fromFills(TradeType.BUY, List.of(first, highPrecisionSecond, future), model);
            assertNumEquals(high.numOf(101), prefix.getCost());
            assertCost(prefix.getCost(), new Position(extended, model, new ZeroCostModel()), 4);
        }
    }

    @Test
    void futureFeePrecisionCannotChangePartialEntryOrExitCost() {
        NumFactory low = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.HALF_UP));
        NumFactory high = DecimalNumFactory.getInstance(new MathContext(16, RoundingMode.HALF_UP));
        RecordedTradeCostModel model = RecordedTradeCostModel.INSTANCE;
        Trade entry = Trade.fromFills(TradeType.BUY, List.of(fill(low, TradeType.BUY, 1, low.one(), low.zero())),
                model);
        for (TradeType side : TradeType.values()) {
            TradeFill first = fill(low, side, 2, low.one(), low.hundred());
            TradeFill second = fill(low, side, 4, low.one(), low.one());
            Trade lowFuture = Trade.fromFills(side, List.of(first, second, fill(low, side, 8, low.one(), low.zero())),
                    model);
            Trade highFuture = Trade.fromFills(side, List.of(first, second, fill(low, side, 8, low.one(), high.zero())),
                    model);
            Position lowPosition = side == TradeType.BUY ? new Position(lowFuture, model, new ZeroCostModel())
                    : new Position(entry, lowFuture, model, new ZeroCostModel());
            Position highPosition = side == TradeType.BUY ? new Position(highFuture, model, new ZeroCostModel())
                    : new Position(entry, highFuture, model, new ZeroCostModel());

            assertNumEquals(low.hundred(), model.calculate(lowPosition, 4));
            assertNumEquals(model.calculate(lowPosition, 4), model.calculate(highPosition, 4));
            assertNumEquals(model.calculate(lowPosition), model.calculate(lowPosition, 8));
            assertNumEquals(model.calculate(highPosition), model.calculate(highPosition, 8));
        }
    }

    @ParameterizedTest
    @MethodSource("factories")
    void rawFillZeroDoesNotInspectModeledExports(NumFactory factory) {
        List<TradeFill> recorded = List.of(new TradeFill(2, null, NaN.NaN, NaN.NaN, factory.one(), null, null, null),
                new TradeFill(8, null, NaN.NaN, NaN.NaN, NaN.NaN, null, null, null));
        Trade entry = tradeWithFills(NaN.NaN, NaN.NaN, NaN.NaN, recorded, () -> {
            throw new AssertionError("Recorded calculations must not allocate modeled fees");
        });
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertNumEquals(factory.zero(), RecordedTradeCostModel.INSTANCE.calculate(position, 1));
        assertNumEquals(factory.one(), RecordedTradeCostModel.INSTANCE.calculate(position, 5));
        assertTrue(RecordedTradeCostModel.INSTANCE.calculate(position, 8).isNaN());
    }

    @Test
    void legacyExportedFillsEstablishFullVisibilityWithoutSupplyingPartialFees() {
        NumFactory factory = DoubleNumFactory.getInstance();
        List<TradeFill> exported = List.of(fill(factory, TradeType.BUY, 2, factory.one(), factory.one()),
                fill(factory, TradeType.BUY, 8, factory.one(), factory.two()));
        Trade entry = legacyTrade(factory, () -> exported);
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertCost(factory.zero(), position, 1);
        assertUnknownCost(position, 5);
        assertCost(factory.three(), position, 8);
        assertCost(factory.three(), position, 10);
        assertNumEquals(factory.three(), RecordedTradeCostModel.INSTANCE.calculate(position));
    }

    @Test
    void failedLegacyFillInspectionDoesNotAssumeFullVisibility() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Trade entry = legacyTrade(factory, () -> {
            throw new ArithmeticException("Modeled fee allocation is unavailable");
        });
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertCost(factory.zero(), position, 1);
        assertUnknownCost(position, 2);
        assertUnknownCost(position, 10);
        assertNumEquals(factory.three(), RecordedTradeCostModel.INSTANCE.calculate(position));
    }

    @Test
    void missingLegacyFillIndicesRemainUnknownWhileEmptyExportsKeepScalarSemantics() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Trade missingEntry = legacyTrade(factory, () -> null);
        Position missingPosition = new Position(missingEntry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertUnknownCost(missingPosition, 10);

        Trade emptyEntry = legacyTrade(factory, List::of);
        Position emptyPosition = new Position(emptyEntry, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());

        assertCost(factory.zero(), emptyPosition, 1);
        assertCost(factory.three(), emptyPosition, 2);
    }

    private static Trade legacyTrade(NumFactory factory, Supplier<List<TradeFill>> exportedFills) {
        return tradeWithFills(factory.hundred(), factory.two(), factory.three(), null, exportedFills);
    }

    private static Trade tradeWithFills(Num price, Num amount, Num cost, List<TradeFill> recordedFills,
            Supplier<List<TradeFill>> exportedFills) {
        return new Trade() {
            @Override
            public TradeType getType() {
                return TradeType.BUY;
            }

            @Override
            public int getIndex() {
                return 2;
            }

            @Override
            public Num getPricePerAsset() {
                return price;
            }

            @Override
            public Num getNetPrice() {
                return price.plus(cost.dividedBy(amount));
            }

            @Override
            public Num getAmount() {
                return amount;
            }

            @Override
            public Num getCost() {
                return cost;
            }

            @Override
            public CostModel getCostModel() {
                return RecordedTradeCostModel.INSTANCE;
            }

            @Override
            public List<TradeFill> getRecordedFills() {
                return recordedFills;
            }

            @Override
            public List<TradeFill> getFills() {
                return exportedFills.get();
            }
        };
    }

    private static Stream<NumFactory> factories() {
        return Stream.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance());
    }

    private static Stream<Arguments> factoriesAndSides() {
        return factories()
                .flatMap(factory -> Stream.of(TradeType.BUY, TradeType.SELL).map(side -> Arguments.of(factory, side)));
    }

    private static Position splitExit(NumFactory factory, TradeType entryType, Num futureFee) {
        TradeType exitType = entryType.complementType();
        Trade entry = Trade.fromFills(entryType, List.of(fill(factory, entryType, 2, factory.two(), factory.one())),
                RecordedTradeCostModel.INSTANCE);
        // Fill indices determine visibility even when the supplied list is not sorted.
        Trade exit = Trade.fromFills(exitType, List.of(fill(factory, exitType, 12, factory.one(), futureFee),
                fill(factory, exitType, 8, factory.one(), factory.one())), RecordedTradeCostModel.INSTANCE);
        return new Position(entry, exit, RecordedTradeCostModel.INSTANCE, new ZeroCostModel());
    }

    private static TradeFill fill(NumFactory factory, TradeType type, int index, Num amount, Num fee) {
        ExecutionSide side = type == TradeType.BUY ? ExecutionSide.BUY : ExecutionSide.SELL;
        return new TradeFill(index, null, factory.hundred(), amount, fee, side, null, null);
    }

    private static void assertCost(Num expected, Position position, int finalIndex) {
        assertNumEquals(expected, RecordedTradeCostModel.INSTANCE.calculate(position, finalIndex));
        assertNumEquals(expected, position.getPositionCost(finalIndex));
    }

    private static void assertUnknownCost(Position position, int finalIndex) {
        assertTrue(RecordedTradeCostModel.INSTANCE.calculate(position, finalIndex).isNaN());
        assertTrue(position.getPositionCost(finalIndex).isNaN());
    }
}
