/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.ta4j.core.ExecutionSide;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.TradeFill;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class LinearBorrowingCostModelTest {

    private CostModel borrowingModel;

    @BeforeEach
    public void setUp() throws Exception {
        borrowingModel = new LinearBorrowingCostModel(0.01);
    }

    @Test
    public void rejectsNonFiniteFeeAndReturnsNaNForNewPosition() {
        assertThrows(IllegalArgumentException.class, () -> new LinearBorrowingCostModel(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new LinearBorrowingCostModel(Double.POSITIVE_INFINITY));
        assertTrue(new LinearBorrowingCostModel(0.01).calculate(new Position()).isNaN());
        assertTrue(new LinearBorrowingCostModel(0.01).calculate(new Position(), 3).isNaN());
    }

    @Test
    public void calculateZeroTest() {
        // Price - Amount calculation Test
        Num price = DoubleNum.valueOf(100);
        Num amount = DoubleNum.valueOf(2);
        Num cost = borrowingModel.calculate(price, amount);

        assertNumEquals(DoubleNum.valueOf(0), cost);
    }

    @Test
    public void calculateBuyPosition() {
        // Holding a bought asset should not incur borrowing costs
        int holdingPeriod = 2;
        Trade entry = Trade.buyAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.sellAt(holdingPeriod, DoubleNum.valueOf(110), DoubleNum.valueOf(1));

        Position position = new Position(entry, exit, new ZeroCostModel(), borrowingModel);

        Num costsFromPosition = position.getHoldingCost();
        Num costsFromModel = borrowingModel.calculate(position, holdingPeriod);

        assertNumEquals(costsFromModel, costsFromPosition);
        assertNumEquals(costsFromModel, DoubleNum.valueOf(0));
    }

    @Test
    public void calculateSellPosition() {
        // Short selling incurs borrowing costs
        int holdingPeriod = 2;
        Trade entry = Trade.sellAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.buyAt(holdingPeriod, DoubleNum.valueOf(110), DoubleNum.valueOf(1));

        Position position = new Position(entry, exit, new ZeroCostModel(), borrowingModel);

        Num costsFromPosition = position.getHoldingCost();
        Num costsFromModel = borrowingModel.calculate(position, holdingPeriod);

        assertNumEquals(costsFromModel, costsFromPosition);
        assertNumEquals(costsFromModel, DoubleNum.valueOf(2));
    }

    @Test
    public void calculateOpenSellPosition() {
        // Short selling incurs borrowing costs. Since position is still open, accounted
        // for until current index
        int currentIndex = 4;
        Position position = new Position(Trade.TradeType.SELL, new ZeroCostModel(), borrowingModel);
        position.operate(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));

        Num costsFromPosition = position.getHoldingCost(currentIndex);
        Num costsFromModel = borrowingModel.calculate(position, currentIndex);

        assertNumEquals(costsFromModel, costsFromPosition);
        assertNumEquals(costsFromModel, DoubleNum.valueOf(4));
    }

    @Test
    public void openShortAccruesBorrowingCostOnlyAfterEntry() {
        Position position = new Position(Trade.TradeType.SELL, new ZeroCostModel(), borrowingModel);
        position.operate(5, DoubleNum.valueOf(100), DoubleNum.valueOf(1));

        assertNumEquals(0, position.getHoldingCost(2));
        assertNumEquals(0, position.getHoldingCost(5));
        assertNumEquals(4, position.getHoldingCost(9));
    }

    @Test
    public void entryValueAndIndexDistanceIgnoreChangedExitMark() {
        Position position = new Position(Trade.sellAt(10, DoubleNum.valueOf(100), DoubleNum.valueOf(2)),
                Trade.buyAt(14, DoubleNum.valueOf(250), DoubleNum.valueOf(2)), new ZeroCostModel(), borrowingModel);
        assertNumEquals(8, position.getHoldingCost(9));
        assertNumEquals(8, position.getHoldingCost(14));
        assertNumEquals(8, position.getHoldingCost());
    }

    @Test
    public void batchCostsRespectClosedPositionObservationIndex() {
        Position position = new Position(Trade.sellAt(2, DoubleNum.valueOf(100), DoubleNum.valueOf(2)),
                Trade.buyAt(5, DoubleNum.valueOf(110), DoubleNum.valueOf(2)), new ZeroCostModel(), borrowingModel);

        Num[] costs = borrowingModel.calculate(position, 1, 7);
        assertNumEquals(0, costs[0]);
        assertNumEquals(0, costs[1]);
        assertNumEquals(2, costs[2]);
        assertNumEquals(4, costs[3]);
        assertNumEquals(6, costs[4]);
        assertNumEquals(6, costs[5]);
        assertNumEquals(6, costs[6]);
    }

    @Test
    public void batchCostsRejectInvalidRangesAndNullPosition() {
        Position position = new Position(Trade.sellAt(2, DoubleNum.valueOf(100), DoubleNum.valueOf(2)),
                new ZeroCostModel(), borrowingModel);

        assertThrows(NullPointerException.class, () -> borrowingModel.calculate(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> borrowingModel.calculate(position, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> borrowingModel.calculate(position, 3, 2));
        assertThrows(IllegalArgumentException.class, () -> borrowingModel.calculate(position, 0, Integer.MAX_VALUE));
    }

    @Test
    public void testEquality() {
        LinearBorrowingCostModel model = new LinearBorrowingCostModel(0.1);
        CostModel modelSameClass = new LinearBorrowingCostModel(0.2);
        CostModel modelSameFee = new LinearBorrowingCostModel(0.1);
        CostModel modelSameFeeLongOnly = new LinearBorrowingCostModel(0.1,
                LinearBorrowingCostModel.Applicability.LONG_ONLY);
        CostModel modelOther = new ZeroCostModel();

        boolean equality = model.equals(modelSameFee);
        boolean inequality1 = model.equals(modelSameClass);
        boolean inequality2 = model.equals(modelSameFeeLongOnly);
        boolean inequality3 = model.equals(modelOther);

        assertTrue(equality);
        assertFalse(inequality1);
        assertFalse(inequality2);
        assertFalse(inequality3);
    }

    @Test
    public void buyPositionIncursCostWithBothApplicability() {
        CostModel model = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.BOTH);
        int holdingPeriod = 2;
        Trade entry = Trade.buyAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.sellAt(holdingPeriod, DoubleNum.valueOf(110), DoubleNum.valueOf(1));
        Position position = new Position(entry, exit, new ZeroCostModel(), model);

        assertNumEquals(DoubleNum.valueOf(2), model.calculate(position, holdingPeriod));
    }

    @Test
    public void sellPositionIncursCostWithBothApplicability() {
        CostModel model = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.BOTH);
        int holdingPeriod = 2;
        Trade entry = Trade.sellAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.buyAt(holdingPeriod, DoubleNum.valueOf(90), DoubleNum.valueOf(1));
        Position position = new Position(entry, exit, new ZeroCostModel(), model);

        assertNumEquals(DoubleNum.valueOf(2), model.calculate(position, holdingPeriod));
    }

    @Test
    public void buyPositionIncursCostWithLongOnlyApplicability() {
        CostModel model = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.LONG_ONLY);
        int holdingPeriod = 2;
        Trade entry = Trade.buyAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.sellAt(holdingPeriod, DoubleNum.valueOf(110), DoubleNum.valueOf(1));
        Position position = new Position(entry, exit, new ZeroCostModel(), model);

        assertNumEquals(DoubleNum.valueOf(2), model.calculate(position, holdingPeriod));
    }

    @Test
    public void sellPositionHasNoCostWithLongOnlyApplicability() {
        CostModel model = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.LONG_ONLY);
        int holdingPeriod = 2;
        Trade entry = Trade.sellAt(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));
        Trade exit = Trade.buyAt(holdingPeriod, DoubleNum.valueOf(90), DoubleNum.valueOf(1));
        Position position = new Position(entry, exit, new ZeroCostModel(), model);

        assertNumEquals(DoubleNum.valueOf(0), model.calculate(position, holdingPeriod));
    }

    @Test
    public void openBuyPositionIncursCostWithLongOnlyApplicability() {
        CostModel model = new LinearBorrowingCostModel(0.01, LinearBorrowingCostModel.Applicability.LONG_ONLY);
        int currentIndex = 4;
        Position position = new Position(Trade.TradeType.BUY, new ZeroCostModel(), model);
        position.operate(0, DoubleNum.valueOf(100), DoubleNum.valueOf(1));

        assertNumEquals(DoubleNum.valueOf(4), model.calculate(position, currentIndex));
    }

    @Test
    public void constructorRejectsNullApplicability() {
        assertThrows(NullPointerException.class, () -> new LinearBorrowingCostModel(0.01, null));
    }

    @ParameterizedTest
    @MethodSource("numFactories")
    void unknownTransactionFeeDoesNotAffectBorrowingBeforeEntry(NumFactory factory) {
        TradeFill fill = new TradeFill(5, null, factory.hundred(), factory.one(), NaN.NaN, ExecutionSide.SELL, null,
                null);
        Trade entry = Trade.fromFill(Trade.TradeType.SELL, fill);
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, borrowingModel);

        assertNumEquals(factory.zero(), position.getHoldingCost(3));
        assertNumEquals(factory.zero(), position.getHoldingCost(5));
        assertNumEquals(factory.numOf(4), position.getHoldingCost(9));
        assertNumEquals(factory.zero(), position.getPositionCost(3));
        assertTrue(position.getPositionCost(5).isNaN());
        assertTrue(position.getPositionCost(9).isNaN());
        assertTrue(entry.getFills().getFirst().fee().isNaN());
        assertTrue(entry.getCost().isNaN());
        assertTrue(entry.getNetPrice().isNaN());
    }

    @ParameterizedTest
    @MethodSource("numFactories")
    void amountFactorySuppliesZeroBeforeAnUnknownPriceIsNeeded(NumFactory factory) {
        Trade entry = Trade.sellAt(5, NaN.NaN, factory.one());
        Position position = new Position(entry, entry.getCostModel(), borrowingModel);

        assertNumEquals(factory.zero(), position.getHoldingCost(3));
        assertTrue(position.getHoldingCost(5).isNaN());
        assertTrue(position.getHoldingCost(9).isNaN());
    }

    @ParameterizedTest
    @MethodSource("numFactories")
    void excludedSideHasZeroBorrowingCostWithUnknownTransactionFee(NumFactory factory) {
        TradeFill fill = new TradeFill(5, null, factory.hundred(), factory.one(), NaN.NaN, ExecutionSide.BUY, null,
                null);
        Trade entry = Trade.fromFill(Trade.TradeType.BUY, fill);
        Position position = new Position(entry, RecordedTradeCostModel.INSTANCE, borrowingModel);

        assertNumEquals(factory.zero(), position.getHoldingCost(3));
        assertNumEquals(factory.zero(), position.getHoldingCost(5));
        assertNumEquals(factory.zero(), position.getHoldingCost(9));
        assertTrue(position.getPositionCost(5).isNaN());
        assertTrue(position.getPositionCost(9).isNaN());
        assertTrue(entry.getFills().getFirst().fee().isNaN());
    }

    @Test
    void borrowingCostRemainsUnknownWithoutANumericSource() {
        Trade entry = Trade.sellAt(5, NaN.NaN, NaN.NaN);
        Position position = new Position(entry, entry.getCostModel(), borrowingModel);

        assertTrue(position.getHoldingCost(3).isNaN());
    }

    private static Stream<NumFactory> numFactories() {
        return Stream.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance());
    }
}
