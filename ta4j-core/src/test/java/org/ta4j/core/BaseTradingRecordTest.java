/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.analysis.AnalysisContext;
import org.ta4j.core.analysis.AnalysisWindow;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.OpenPositionHandling;
import org.ta4j.core.analysis.cost.CostModel;
import org.ta4j.core.analysis.cost.FixedTransactionCostModel;
import org.ta4j.core.analysis.cost.ZeroCostModel;
import org.ta4j.core.criteria.ExpectancyCriterion;
import org.ta4j.core.criteria.NumberOfLosingPositionsCriterion;
import org.ta4j.core.criteria.NumberOfPositionsCriterion;
import org.ta4j.core.criteria.NumberOfWinningPositionsCriterion;
import org.ta4j.core.criteria.PositionsRatioCriterion;
import org.ta4j.core.criteria.SqnCriterion;
import org.ta4j.core.criteria.helpers.VarianceCriterion;
import org.ta4j.core.criteria.pnl.GrossLossCriterion;
import org.ta4j.core.criteria.pnl.GrossProfitCriterion;
import org.ta4j.core.criteria.pnl.GrossProfitLossRatioCriterion;
import org.ta4j.core.criteria.pnl.GrossReturnCriterion;
import org.ta4j.core.criteria.pnl.NetProfitCriterion;
import org.ta4j.core.criteria.pnl.NetProfitLossCriterion;
import org.ta4j.core.criteria.pnl.NetProfitLossRatioCriterion;
import org.ta4j.core.criteria.pnl.NetReturnCriterion;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

class BaseTradingRecordTest {

    private final NumFactory numFactory = DoubleNumFactory.getInstance();

    @Test
    void legacyRecordStreamHasNoHoldingCostsAndRemainsWritable() throws Exception {
        // Written by the pre-settlement implementation at 1345d33.
        byte[] data;
        try (InputStream resource = getClass().getResourceAsStream("/data/record-before-holding-costs.b64")) {
            assertNotNull(resource);
            data = Base64.getMimeDecoder().decode(resource.readAllBytes());
        }
        BaseTradingRecord restored;
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(data))) {
            restored = (BaseTradingRecord) input.readObject();
        }
        assertEquals(numFactory.zero(), restored.getPositions().getFirst().getHoldingCost());
        assertEquals(numFactory.zero(), restored.getCurrentPosition().getHoldingCost());
        assertEquals(numFactory.two(), restored.getCurrentPosition().getEntry().getAmount());
        restored.recordHoldingCost(2, numFactory.numOf(6));
        restored.operate(Trade.sellAt(3, numFactory.numOf(110), numFactory.two()));
        assertEquals(numFactory.numOf(6), restored.getPositions().get(1).getHoldingCost());
        assertEquals(numFactory.numOf(14), restored.getPositions().get(1).getProfit());
    }

    @Test
    void copyingARecordedPositionPreservesItsCostsWithoutChargingLaterPositions() {
        BaseTradingRecord source = new BaseTradingRecord();
        source.operate(Trade.buyAt(0, numFactory.hundred(), numFactory.one()));
        source.recordHoldingCost(1, numFactory.two());
        source.operate(Trade.sellAt(2, numFactory.numOf(110), numFactory.one()));
        BaseTradingRecord copy = new BaseTradingRecord(source.getPositions().getFirst());
        assertEquals(numFactory.two(), copy.getPositions().getFirst().getHoldingCost());
        copy.operate(Trade.buyAt(3, numFactory.hundred(), numFactory.one()));
        copy.operate(Trade.sellAt(4, numFactory.numOf(110), numFactory.one()));
        assertEquals(numFactory.zero(), copy.getPositions().get(1).getHoldingCost());
        assertEquals(numFactory.numOf(18),
                copy.getPositions().stream().map(Position::getProfit).reduce(numFactory.zero(), Num::plus));
    }

    @Test
    void copyingRecordedPositionListsPreservesEachLotsCosts() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BaseTradingRecord source = new BaseTradingRecord();
            source.operate(Trade.buyAt(0, nums.hundred(), nums.one()));
            source.operate(Trade.buyAt(1, nums.hundred(), nums.three()));
            source.recordHoldingCost(2, nums.numOf(8));
            BaseTradingRecord openCopy = new BaseTradingRecord(source.getOpenPositions());
            assertEquals(nums.two(), openCopy.getOpenPositions().get(0).getHoldingCost());
            assertEquals(nums.numOf(6), openCopy.getOpenPositions().get(1).getHoldingCost());
            for (BaseTradingRecord record : List.of(source, openCopy)) {
                record.operate(Trade.sellAt(3, nums.numOf(110), nums.one()));
                record.operate(Trade.sellAt(4, nums.numOf(110), nums.three()));
            }
            BaseTradingRecord closedCopy = new BaseTradingRecord(source.getPositions());
            for (BaseTradingRecord copy : List.of(openCopy, closedCopy)) {
                assertEquals(nums.two(), copy.getPositions().get(0).getHoldingCost());
                assertEquals(nums.numOf(6), copy.getPositions().get(1).getHoldingCost());
                assertEquals(nums.numOf(32),
                        copy.getPositions().stream().map(Position::getProfit).reduce(nums.zero(), Num::plus));
                copy.operate(Trade.buyAt(5, nums.hundred(), nums.one()));
                copy.operate(Trade.sellAt(6, nums.numOf(110), nums.one()));
                assertEquals(nums.zero(), copy.getPositions().get(2).getHoldingCost());
            }
        }
    }

    @Test
    void copiedOpenPositionsAdvanceAutomaticFillIndicesPastImportedSettlements() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            for (TradeType type : TradeType.values()) {
                for (int sign : new int[] { 1, -1 }) {
                    BaseTradingRecord source = new BaseTradingRecord(type);
                    source.operate(new BaseTrade(0, type, nums.hundred(), nums.three(), new ZeroCostModel()));
                    source.recordHoldingCost(5, nums.numOf(6 * sign));
                    ExecutionSide exitSide = type == TradeType.BUY ? ExecutionSide.SELL : ExecutionSide.BUY;
                    Num exitPrice = nums.numOf(type == TradeType.BUY ? 110 : 90);
                    for (BaseTradingRecord record : List.of(source,
                            new BaseTradingRecord(source.getOpenPositions().getFirst()),
                            new BaseTradingRecord(source.getOpenPositions()))) {
                        record.operate(fill(exitSide, exitPrice, nums.one()));
                        assertEquals(6, record.getLastTrade().getIndex());
                        assertEquals(nums.numOf(2 * sign), record.getPositions().getFirst().getHoldingCost());
                        assertEquals(nums.numOf(10 - 2 * sign), record.getPositions().getFirst().getProfit());
                        assertEquals(nums.numOf(4 * sign), record.getCurrentPosition().getHoldingCost());
                        record.operate(fill(exitSide, exitPrice, nums.two()));
                        assertEquals(7, record.getLastTrade().getIndex());
                        assertTrue(record.isClosed());
                        assertEquals(nums.numOf(4 * sign), record.getPositions().get(1).getHoldingCost());
                        assertEquals(nums.numOf(20 - 4 * sign), record.getPositions().get(1).getProfit());
                    }
                }
            }
        }
    }

    @Test
    void copyingMixedPositionListsDoesNotMatchExitsAgainstOtherSourcesOpenLots() {
        for (TradeType type : TradeType.values()) {
            BaseTradingRecord openSource = new BaseTradingRecord(type);
            BaseTradingRecord closedSource = new BaseTradingRecord(type);
            openSource.operate(new BaseTrade(0, type, numFactory.hundred(), numFactory.one(), new ZeroCostModel()));
            openSource.recordHoldingCost(2, numFactory.two());
            closedSource
                    .operate(new BaseTrade(1, type, numFactory.numOf(120), numFactory.three(), new ZeroCostModel()));
            closedSource.recordHoldingCost(2, numFactory.numOf(6));
            closedSource.operate(new BaseTrade(3, type.complementType(),
                    numFactory.numOf(type == TradeType.BUY ? 130 : 110), numFactory.three(), new ZeroCostModel()));
            Position open = openSource.getOpenPositions().getFirst();
            Position closed = closedSource.getPositions().getFirst();
            for (List<Position> positions : List.of(List.of(open, closed), List.of(closed, open))) {
                BaseTradingRecord copy = new BaseTradingRecord(positions);
                assertEquals(numFactory.numOf(120), copy.getPositions().getFirst().getEntry().getPricePerAsset());
                assertEquals(numFactory.three(), copy.getPositions().getFirst().getEntry().getAmount());
                assertEquals(numFactory.numOf(6), copy.getPositions().getFirst().getHoldingCost());
                assertEquals(numFactory.numOf(24), copy.getPositions().getFirst().getProfit());
                assertEquals(numFactory.hundred(), copy.getCurrentPosition().getEntry().getPricePerAsset());
                assertEquals(numFactory.one(), copy.getCurrentPosition().getEntry().getAmount());
                assertEquals(numFactory.two(), copy.getCurrentPosition().getHoldingCost());
                copy.operate(new BaseTrade(4, type.complementType(), numFactory.numOf(type == TradeType.BUY ? 110 : 90),
                        numFactory.one(), new ZeroCostModel()));
                assertEquals(numFactory.numOf(8), copy.getPositions().get(1).getProfit());
            }
        }
    }

    @Test
    void incompatibleSettlementNumbersAreRejectedWithoutChangingLotShares() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            NumFactory other = nums instanceof DoubleNumFactory ? DecimalNumFactory.getInstance()
                    : DoubleNumFactory.getInstance();
            BaseTradingRecord record = new BaseTradingRecord();
            record.operate(Trade.buyAt(0, nums.hundred(), nums.one()));
            record.operate(Trade.buyAt(1, nums.hundred(), nums.three()));
            record.recordHoldingCost(2, nums.numOf(8));
            assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(3, other.one()));
            assertEquals(nums.two(), record.getOpenPositions().get(0).getHoldingCost());
            assertEquals(nums.numOf(6), record.getOpenPositions().get(1).getHoldingCost());
            record.recordHoldingCost(3, nums.numOf(-4));
            record.operate(Trade.sellAt(4, nums.numOf(110), nums.numOf(4)));
            assertEquals(nums.numOf(36),
                    record.getPositions().stream().map(Position::getProfit).reduce(nums.zero(), Num::plus));
        }
    }

    @Test
    void recordedHoldingCostsAreProportionalIndexedAndSnapshotSafe() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            for (int sign : new int[] { 1, -1 }) {
                BaseTradingRecord record = new BaseTradingRecord();
                record.operate(Trade.buyAt(1, nums.hundred(), nums.one()));
                record.operate(Trade.buyAt(2, nums.hundred(), nums.three()));
                Position before = record.getCurrentPosition();
                record.recordHoldingCost(7, nums.numOf(8 * sign));
                List<Position> lots = record.getOpenPositions();
                assertEquals(nums.zero(), before.getHoldingCost());
                assertEquals(nums.numOf(2 * sign), lots.get(0).getHoldingCost());
                assertEquals(nums.numOf(6 * sign), lots.get(1).getHoldingCost());
                assertEquals(nums.zero(), lots.get(0).getHoldingCost(6));
                assertEquals(nums.numOf(2 * sign), lots.get(0).getHoldingCost(7));
                assertEquals(nums.numOf(8 * sign), record.getCurrentPosition().getHoldingCost());
                record.operate(Trade.sellAt(8, nums.numOf(110), nums.numOf(4)));
                Num profit = record.getPositions().stream().map(Position::getProfit).reduce(nums.zero(), Num::plus);
                assertEquals(nums.numOf(40 - 8 * sign), profit);
            }
        }
    }

    @Test
    void recordedDecimalHoldingCostsConserveExactlyRepresentableShares() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.HALF_UP));
        for (int sign : new int[] { 1, -1 }) {
            BaseTradingRecord record = new BaseTradingRecord();
            for (int i = 0; i < 20; i++) {
                record.operate(Trade.buyAt(i, nums.one(), nums.one()));
            }
            record.recordHoldingCost(20, nums.numOf(20 * sign));

            List<Position> lots = record.getOpenPositions();
            assertEquals(20, lots.size());
            BigDecimal total = BigDecimal.ZERO;
            for (Position lot : lots) {
                assertEquals(0, lot.getHoldingCost(19).bigDecimalValue().signum());
                BigDecimal share = lot.getHoldingCost(20).bigDecimalValue();
                assertEquals(0, BigDecimal.valueOf(sign).compareTo(share));
                total = total.add(share);
            }
            assertEquals(0, BigDecimal.valueOf(20 * sign).compareTo(total));
        }
    }

    @Test
    void recordedDecimalHoldingCostsDoNotRoundIntermediateProportions() {
        for (RoundingMode roundingMode : List.of(RoundingMode.HALF_UP, RoundingMode.UNNECESSARY)) {
            NumFactory nums = DecimalNumFactory.getInstance(new MathContext(1, roundingMode));
            for (int sign : new int[] { 1, -1 }) {
                BaseTradingRecord record = new BaseTradingRecord();
                record.operate(fill(ExecutionSide.BUY, nums.one(), nums.one()));
                record.operate(fill(ExecutionSide.BUY, nums.one(), nums.two()));
                record.recordHoldingCost(2, nums.numOf(3 * sign));

                List<Position> lots = record.getOpenPositions();
                assertEquals(0, BigDecimal.valueOf(sign).compareTo(lots.get(0).getHoldingCost(2).bigDecimalValue()));
                assertEquals(0,
                        BigDecimal.valueOf(2 * sign).compareTo(lots.get(1).getHoldingCost(2).bigDecimalValue()));
            }
        }
    }

    @Test
    void recordedDecimalHoldingCostsRetainMixedPrecision() {
        NumFactory low = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.HALF_UP));
        MathContext highContext = new MathContext(2, RoundingMode.DOWN);
        NumFactory high = DecimalNumFactory.getInstance(highContext);
        for (int sign : new int[] { 1, -1 }) {
            BaseTradingRecord record = new BaseTradingRecord();
            record.operate(fill(ExecutionSide.BUY, low.one(), low.one()));
            record.operate(fill(ExecutionSide.BUY, high.one(), high.two()));
            record.recordHoldingCost(2, low.numOf(3 * sign));

            List<Position> lots = record.getOpenPositions();
            DecimalNum first = (DecimalNum) lots.get(0).getHoldingCost(2);
            assertEquals(highContext, first.getMathContext());
            assertEquals(0, BigDecimal.valueOf(sign).compareTo(first.bigDecimalValue()));
            assertEquals(0, BigDecimal.valueOf(2 * sign).compareTo(lots.get(1).getHoldingCost(2).bigDecimalValue()));
        }
    }

    @Test
    void recordedDecimalHoldingCostsRetainRoundingForUnrepresentableShares() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.HALF_UP));
        for (int sign : new int[] { 1, -1 }) {
            for (int secondAmount : new int[] { 2, 7 }) {
                BaseTradingRecord record = new BaseTradingRecord();
                record.operate(Trade.buyAt(0, nums.one(), nums.one()));
                record.operate(Trade.buyAt(1, nums.one(), nums.numOf(secondAmount)));
                record.recordHoldingCost(2, nums.numOf(sign));

                List<Position> lots = record.getOpenPositions();
                BigDecimal first = BigDecimal.valueOf(sign * (secondAmount == 2 ? 3 : 1), 1);
                BigDecimal last = BigDecimal.valueOf(sign).subtract(first);
                assertEquals(0, first.compareTo(lots.get(0).getHoldingCost(2).bigDecimalValue()));
                assertEquals(0, last.compareTo(lots.get(1).getHoldingCost(2).bigDecimalValue()));
            }
        }
    }

    @Test
    void recordedDecimalHoldingCostsRetainRoundingAcrossLargeExponentGap() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.HALF_UP));
        Num tiny = nums.numOf("1e-1000000");
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, nums.one(), tiny));
        record.operate(Trade.buyAt(1, nums.one(), nums.one()));
        record.recordHoldingCost(2, nums.one());

        List<Position> lots = record.getOpenPositions();
        assertEquals(0, tiny.bigDecimalValue().compareTo(lots.get(0).getHoldingCost(2).bigDecimalValue()));
        assertEquals(0, BigDecimal.ONE.compareTo(lots.get(1).getHoldingCost(2).bigDecimalValue()));
    }

    @Test
    void partialClosesPreserveHoldingCostSharesForEveryMatchPolicy() {
        for (ExecutionMatchPolicy policy : ExecutionMatchPolicy.values()) {
            BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, policy, new ZeroCostModel(),
                    new ZeroCostModel(), null, null);
            record.operate(new BaseTrade(0, Instant.EPOCH, numFactory.hundred(), numFactory.three(), numFactory.zero(),
                    ExecutionSide.BUY, "entry", "lot"));
            record.recordHoldingCost(2, numFactory.numOf(6));
            record.operate(new BaseTrade(3, Instant.EPOCH, numFactory.numOf(110), numFactory.one(), numFactory.zero(),
                    ExecutionSide.SELL, "partial-exit", "lot"));
            assertEquals(numFactory.two(), record.getPositions().getFirst().getHoldingCost(), policy.name());
            assertEquals(numFactory.numOf(4), record.getCurrentPosition().getHoldingCost(), policy.name());
            record.recordHoldingCost(4, numFactory.numOf(-2));
            record.operate(new BaseTrade(5, Instant.EPOCH, numFactory.numOf(110), numFactory.two(), numFactory.zero(),
                    ExecutionSide.SELL, "final-exit", "lot"));
            assertEquals(numFactory.two(), record.getPositions().get(1).getHoldingCost(), policy.name());
            assertEquals(numFactory.numOf(4),
                    record.getPositions().stream().map(Position::getHoldingCost).reduce(numFactory.zero(), Num::plus),
                    policy.name());
        }
    }

    @Test
    void partialClosesSplitExactHoldingCostsWhenTheQuantityRatioDoesNotTerminate() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        for (int sign : new int[] { 1, -1 }) {
            String message = "sign " + sign;
            BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO,
                    new ZeroCostModel(), new ZeroCostModel(), null, null);
            record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), nums.zero(), ExecutionSide.BUY,
                    "entry", "lot"));
            record.recordHoldingCost(2, nums.numOf(6 * sign));
            record.operate(new BaseTrade(3, Instant.EPOCH, nums.numOf(110), nums.one(), nums.zero(), ExecutionSide.SELL,
                    "partial-exit", "lot"));

            Position closed = record.getPositions().getFirst();
            Position open = record.getCurrentPosition();
            assertEquals(nums.numOf(2 * sign), closed.getHoldingCost(), message);
            assertEquals(nums.numOf(4 * sign), open.getHoldingCost(), message);
            assertEquals(nums.zero(), closed.getHoldingCost(1), message);
            assertEquals(nums.numOf(2 * sign), closed.getHoldingCost(2), message);
            assertEquals(nums.zero(), open.getHoldingCost(1), message);
            assertEquals(nums.numOf(4 * sign), open.getHoldingCost(3), message);
            assertEquals(nums.numOf(10 - 2 * sign), closed.getProfit(), message);
            assertEquals(nums.two(), open.getEntry().getAmount(), message);

            record.operate(new BaseTrade(5, Instant.EPOCH, nums.numOf(110), nums.two(), nums.zero(), ExecutionSide.SELL,
                    "final-exit", "lot"));
            assertEquals(nums.numOf(6 * sign),
                    record.getPositions().stream().map(Position::getHoldingCost).reduce(nums.zero(), Num::plus),
                    message);
        }
    }

    @Test
    void partialClosesLeaveTheLotUnchangedWhenAHoldingCostShareIsUnrepresentable() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(Trade.buyAt(0, nums.hundred(), nums.three()));
        record.recordHoldingCost(1, nums.numOf(6));
        record.recordHoldingCost(2, nums.numOf(5));

        assertThrows(ArithmeticException.class, () -> record.exit(3, nums.numOf(110), nums.one()));

        assertTrue(record.getPositions().isEmpty());
        assertEquals(nums.three(), record.getCurrentPosition().getEntry().getAmount());
        assertEquals(nums.numOf(6), record.getCurrentPosition().getHoldingCost(1));
        assertEquals(nums.numOf(11), record.getCurrentPosition().getHoldingCost());
        record.exit(3, nums.numOf(110), nums.three());
        assertEquals(nums.numOf(11), record.getPositions().getFirst().getHoldingCost());
    }

    @Test
    void partialClosesSplitAMixedPrecisionHoldingCostExactly() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2));
        for (int sign : new int[] { 1, -1 }) {
            for (ExecutionMatchPolicy policy : ExecutionMatchPolicy.values()) {
                String message = policy.name() + " " + sign;
                BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, policy, new ZeroCostModel(),
                        new ZeroCostModel(), null, null);
                record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), nums.zero(),
                        ExecutionSide.BUY, "entry", "lot"));
                record.recordHoldingCost(2, twoDigits.numOf(84 * sign));
                record.operate(new BaseTrade(3, Instant.EPOCH, nums.numOf(110), nums.two(), nums.zero(),
                        ExecutionSide.SELL, "partial-exit", "lot"));

                assertDecimal(56 * sign, record.getPositions().getFirst().getHoldingCost(), message);
                assertDecimal(28 * sign, record.getCurrentPosition().getHoldingCost(), message);
            }
        }
    }

    @Test
    void partialClosesSplitAMixedPrecisionEntryFeeExactly() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2));
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), twoDigits.numOf(84),
                ExecutionSide.BUY, "entry", "lot"));
        record.operate(new BaseTrade(3, Instant.EPOCH, nums.numOf(110), nums.two(), nums.zero(), ExecutionSide.SELL,
                "partial-exit", "lot"));

        assertDecimal(56, record.getPositions().getFirst().getEntry().getCost(), "closed entry fee");
        assertDecimal(28, record.getCurrentPosition().getEntry().getCost(), "open entry fee");
    }

    @Test
    void exitsSplitAMixedPrecisionExitFeeExactlyAcrossLots() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2));
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(Trade.buyAt(0, nums.hundred(), nums.two()));
        record.operate(Trade.buyAt(1, nums.hundred(), nums.one()));
        record.operate(new BaseTrade(2, Instant.EPOCH, nums.numOf(110), nums.three(), twoDigits.numOf(84),
                ExecutionSide.SELL, "exit", "exit"));

        List<Position> positions = record.getPositions();
        assertEquals(2, positions.size());
        assertDecimal(56, positions.get(0).getExit().getCost(), "first lot exit fee");
        assertDecimal(28, positions.get(1).getExit().getCost(), "second lot exit fee");
    }

    @Test
    void partialClosesLeaveTheLotUnchangedWhenAMixedPrecisionShareDoesNotFit() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2));
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), nums.three(), ExecutionSide.BUY,
                "entry", "lot"));
        record.recordHoldingCost(2, twoDigits.numOf(85));
        String before = record.toString();

        // The exact share 85 * 2 / 3 = 56.66... has no 2-digit representation.
        assertThrows(ArithmeticException.class, () -> record.exit(3, nums.numOf(110), nums.two()));

        assertEquals(before, record.toString());
        assertTrue(record.getPositions().isEmpty());
        Position open = record.getCurrentPosition();
        assertEquals(nums.three(), open.getEntry().getAmount());
        assertEquals(nums.three(), open.getEntry().getCost());
        assertDecimal(85, open.getHoldingCost(), "open holding cost");
        record.exit(3, nums.numOf(110), nums.three());
        assertDecimal(85, record.getPositions().getFirst().getHoldingCost(), "closed holding cost");
    }

    @Test
    void partialClosesKeepTheRoundedSplitForDoubles() {
        NumFactory nums = DoubleNumFactory.getInstance();
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), nums.two(), ExecutionSide.BUY,
                "entry", "lot"));
        record.recordHoldingCost(2, nums.numOf(7));
        record.operate(new BaseTrade(3, Instant.EPOCH, nums.numOf(110), nums.one(), nums.one(), ExecutionSide.SELL,
                "partial-exit", "lot"));

        // 7 * (1 / 3), not 7 * 1 / 3 = 2.3333333333333335.
        Position closed = record.getPositions().getFirst();
        Position open = record.getCurrentPosition();
        assertEquals(nums.numOf(2.333333333333333), closed.getHoldingCost());
        assertEquals(nums.numOf(4.666666666666667), open.getHoldingCost());
        assertEquals(nums.numOf(0.6666666666666666), closed.getEntry().getCost());
        assertEquals(nums.numOf(1.3333333333333335), open.getEntry().getCost());
        assertEquals(nums.one(), closed.getExit().getCost());
    }

    @Test
    void partialClosesKeepTheRoundedSplitAtFiniteDecimalPrecision() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(32, RoundingMode.HALF_UP));
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.EPOCH, nums.hundred(), nums.three(), nums.two(), ExecutionSide.BUY,
                "entry", "lot"));
        record.recordHoldingCost(2, nums.numOf(5));
        record.operate(new BaseTrade(3, Instant.EPOCH, nums.numOf(110), nums.two(), nums.one(), ExecutionSide.SELL,
                "partial-exit", "lot"));

        // 5 * (2 / 3) at 32 digits, not the exact 10 / 3 =
        // 3.3333333333333333333333333333333.
        Position closed = record.getPositions().getFirst();
        Position open = record.getCurrentPosition();
        assertEquals(nums.numOf("3.3333333333333333333333333333334"), closed.getHoldingCost());
        assertEquals(nums.numOf("1.6666666666666666666666666666666"), open.getHoldingCost());
        assertEquals(nums.numOf("1.3333333333333333333333333333333"), closed.getEntry().getCost());
        assertEquals(nums.numOf("0.6666666666666666666666666666667"), open.getEntry().getCost());
        assertEquals(nums.one(), closed.getExit().getCost());
    }

    @Test
    void partialClosesRoundAnUnlimitedHoldingCostOnFiniteAmounts() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(32, RoundingMode.HALF_UP));
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.enter(0, nums.hundred(), nums.three());
        record.recordHoldingCost(2, unlimited.numOf(10));
        record.exit(3, nums.numOf(110), nums.one());

        assertEquals(nums.numOf("3.3333333333333333333333333333333"),
                record.getPositions().getFirst().getHoldingCost());
        assertEquals(nums.numOf("6.6666666666666666666666666666667"), record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void partialClosesRoundWhenOnlyTheCloseAmountHasUnlimitedPrecision() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(32, RoundingMode.HALF_UP));
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.enter(0, nums.hundred(), nums.three());
        record.recordHoldingCost(2, nums.numOf(10));
        record.exit(3, nums.numOf(110), unlimited.one());

        assertEquals(nums.numOf("3.3333333333333333333333333333333"),
                record.getPositions().getFirst().getHoldingCost());
        assertEquals(nums.numOf("6.6666666666666666666666666666667"), record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void partialClosesRejectALimitedHoldingCostWhoseExactShareDoesNotFit() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2));
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.enter(0, nums.hundred(), nums.two());
        record.recordHoldingCost(2, twoDigits.numOf(85));
        String before = record.toString();

        // Both amounts are exact, so the share 85 * 1 / 2 = 42.5 must fit two digits;
        // the rounding split (43 and 42) is not used.
        assertThrows(ArithmeticException.class, () -> record.exit(3, nums.numOf(110), nums.one()));

        assertEquals(before, record.toString());
        assertTrue(record.getPositions().isEmpty());
        assertDecimal(85, record.getCurrentPosition().getHoldingCost(), "open holding cost");
    }

    @Test
    void exitsAcrossLotsLeaveTheRecordUnchangedWhenALaterLotFails() {
        NumFactory nums = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(Trade.buyAt(0, nums.hundred(), nums.three()));
        record.operate(Trade.buyAt(1, nums.hundred(), nums.three()));
        record.recordHoldingCost(2, nums.numOf(10));
        List<Position> positionsBefore = record.getPositions();
        String before = record.toString();

        // The first lot closes in full; the second lot's share 5 * 1 / 3 does not
        // terminate.
        assertThrows(ArithmeticException.class, () -> record.exit(3, nums.numOf(110), nums.numOf(4)));

        assertEquals(positionsBefore, record.getPositions());
        assertEquals(before, record.toString());
        List<Position> open = record.getOpenPositions();
        assertEquals(2, open.size());
        assertEquals(nums.numOf(6), open.get(0).getEntry().getAmount().plus(open.get(1).getEntry().getAmount()));
        assertEquals(nums.numOf(10), open.get(0).getHoldingCost().plus(open.get(1).getHoldingCost()));

        record.exit(3, nums.numOf(110), nums.numOf(6));
        List<Position> closed = record.getPositions();
        assertEquals(2, closed.size());
        assertEquals(nums.numOf(5), closed.get(0).getHoldingCost());
        assertEquals(nums.numOf(5), closed.get(1).getHoldingCost());
        assertEquals(3, closed.get(1).getExit().getIndex());
        assertTrue(record.getOpenPositions().isEmpty());
    }

    @Test
    void backdatedExitsCannotConsumeSettledLotsOrPartiallyApplyGroupedFills() {
        for (ExecutionMatchPolicy policy : ExecutionMatchPolicy.values()) {
            for (int amount : new int[] { 1, 3 }) {
                BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, policy, new ZeroCostModel(),
                        new ZeroCostModel(), null, null);
                record.operate(new BaseTrade(0, Instant.EPOCH, numFactory.hundred(), numFactory.three(),
                        numFactory.one(), ExecutionSide.BUY, "entry", "lot"));
                record.recordHoldingCost(4, numFactory.numOf(6));
                Trade backdated = new BaseTrade(2, Instant.EPOCH, numFactory.numOf(110), numFactory.numOf(amount),
                        numFactory.two(), ExecutionSide.SELL, "backdated", "lot");
                assertThrows(IllegalArgumentException.class, () -> record.operate(backdated));
                assertThrows(IllegalArgumentException.class,
                        () -> record.exit(2, numFactory.numOf(110), numFactory.numOf(amount)));
                if (amount == 1) {
                    Trade grouped = Trade.fromFills(TradeType.SELL,
                            List.of(new TradeFill(5, Instant.EPOCH, numFactory.numOf(110), numFactory.one(),
                                    numFactory.one(), ExecutionSide.SELL, "first", "lot"),
                                    new TradeFill(2, Instant.EPOCH, numFactory.numOf(110), numFactory.one(),
                                            numFactory.one(), ExecutionSide.SELL, "backdated", "lot")),
                            new ZeroCostModel());
                    assertThrows(IllegalArgumentException.class, () -> record.operate(grouped));
                }
                assertEquals(numFactory.three(), record.getCurrentPosition().getEntry().getAmount());
                assertEquals(numFactory.numOf(6), record.getCurrentPosition().getHoldingCost());
                assertEquals(numFactory.one(), record.getTotalFees());
                record.operate(new BaseTrade(5, Instant.EPOCH, numFactory.numOf(110), numFactory.three(),
                        numFactory.two(), ExecutionSide.SELL, "exit", "lot"));
                assertEquals(numFactory.numOf(6), record.getPositions().getFirst().getHoldingCost());
                assertEquals(numFactory.numOf(21), record.getPositions().getFirst().getProfit());
            }
        }
    }

    @Test
    void recordedCostRangeAgreesWithIndexedCostsAtFinitePrecision() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.HALF_UP));
        CostModel modeled = modeledHoldingCost(index -> nums.numOf(99), nums.numOf(99), nums);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                modeled, null, null);
        record.enter(0, nums.hundred(), nums.one());
        record.recordHoldingCost(1, nums.numOf("0.6"));
        record.recordHoldingCost(2, nums.numOf("-0.4"));

        Position open = record.getCurrentPosition();
        assertEquals(nums.hundred(), open.getHoldingCost(4));
        for (int firstIndex : new int[] { 0, 2, 3 }) {
            Num[] range = open.getHoldingCostModel().calculate(open, firstIndex, 4);
            for (int offset = 0; offset < range.length; offset++) {
                assertEquals(open.getHoldingCost(firstIndex + offset), range[offset],
                        "first index " + firstIndex + ", offset " + offset);
            }
        }

        record.exit(4, nums.hundred(), nums.one());
        Position closed = record.getPositions().getFirst();
        Num[] range = closed.getHoldingCostModel().calculate(closed, 0, 4);
        assertEquals(closed.getHoldingCost(4), range[4]);
        assertEquals(closed.getHoldingCost(), range[4]);
    }

    @Test
    void recordedCostRangeAgreesWithIndexedCostsForDoubles() {
        NumFactory nums = DoubleNumFactory.getInstance();
        CostModel modeled = modeledHoldingCost(index -> nums.numOf(1e16), nums.numOf(1e16), nums);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                modeled, null, null);
        record.enter(0, nums.hundred(), nums.one());
        record.recordHoldingCost(1, nums.one());
        record.recordHoldingCost(2, nums.one());

        Position open = record.getCurrentPosition();
        Num[] range = open.getHoldingCostModel().calculate(open, 0, 3);
        for (int index = 0; index < range.length; index++) {
            assertEquals(nums.numOf(1e16), open.getHoldingCost(index), "scalar at " + index);
            assertEquals(nums.numOf(1e16), range[index], "range at " + index);
        }
    }

    @Test
    void cumulativePnLSeesTheIndexedRecordedCostsAtFinitePrecision() {
        NumFactory nums = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(nums).withData(100, 100, 100, 100, 100).build();
        // A modeled cost that changes at index 3, so the range both continues the
        // previous fold and starts a new one.
        CostModel modeled = modeledHoldingCost(index -> nums.numOf(index < 3 ? 99 : 98), nums.numOf(98), nums);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                modeled, null, null);
        record.enter(0, nums.hundred(), nums.one());
        record.recordHoldingCost(1, nums.numOf("0.6"));
        record.recordHoldingCost(2, nums.numOf("-0.4"));

        Position open = record.getCurrentPosition();
        CumulativePnL pnl = new CumulativePnL(series, record, 4);
        assertEquals(nums.numOf(-100), pnl.getValue(2));
        assertEquals(nums.numOf(-99), pnl.getValue(3));
        assertEquals(nums.numOf(-99), pnl.getValue(4));
        for (int index = 1; index <= 4; index++) {
            assertEquals(open.getHoldingCost(index).negate(), pnl.getValue(index), "index " + index);
        }
    }

    private static CostModel modeledHoldingCost(IntFunction<Num> byIndex, Num total, NumFactory nums) {
        return new CostModel() {
            @Override
            public Num calculate(Position position, int finalIndex) {
                return byIndex.apply(finalIndex);
            }

            @Override
            public Num calculate(Position position) {
                return total;
            }

            @Override
            public Num calculate(Num price, Num amount) {
                return nums.zero();
            }

            @Override
            public boolean equals(CostModel otherModel) {
                return otherModel == this;
            }
        };
    }

    @Test
    void recordedCostsRetainFiniteHighPrecisionAmounts() {
        NumFactory nums = DecimalNumFactory.getInstance();
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, nums.hundred(), nums.one()));
        Num cost = nums.numOf("1e400");
        record.recordHoldingCost(1, cost);
        assertEquals(cost, record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void largeFiniteSettlementsAllocateWithoutMultiplicationOverflow() {
        for (int sign : new int[] { 1, -1 }) {
            BaseTradingRecord record = new BaseTradingRecord();
            Num amount = numFactory.numOf(1e160);
            Num cost = numFactory.numOf(sign * 1e160);
            record.operate(Trade.buyAt(0, numFactory.one(), amount));
            record.operate(Trade.buyAt(1, numFactory.one(), amount));

            record.recordHoldingCost(2, cost);

            Num expectedShare = numFactory.numOf(sign * 5e159);
            List<Position> lots = record.getOpenPositions();
            assertEquals(expectedShare, lots.get(0).getHoldingCost());
            assertEquals(expectedShare, lots.get(1).getHoldingCost());
            assertEquals(cost, record.getCurrentPosition().getHoldingCost());
            Num closeAmount = amount.dividedBy(numFactory.two());
            record.operate(Trade.sellAt(3, numFactory.one(), closeAmount));
            Num closedShare = expectedShare.dividedBy(numFactory.two());
            assertEquals(closedShare, record.getPositions().getFirst().getHoldingCost());
            assertEquals(closedShare.negate(), record.getPositions().getFirst().getProfit());
            assertEquals(expectedShare.minus(closedShare), record.getOpenPositions().get(0).getHoldingCost());
            assertEquals(expectedShare, record.getOpenPositions().get(1).getHoldingCost());
        }
    }

    @Test
    void highPrecisionSettlementSumsAndSharesRemainFiniteBeyondDoubleRange() {
        NumFactory nums = DecimalNumFactory.getInstance();
        Num amount = nums.numOf("1e400");
        Num cost = nums.numOf("1e400");
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, nums.one(), amount));
        record.operate(Trade.buyAt(1, nums.one(), amount));

        record.recordHoldingCost(2, cost);
        record.recordHoldingCost(2, cost);

        List<Position> lots = record.getOpenPositions();
        assertEquals(cost, lots.get(0).getHoldingCost());
        assertEquals(cost, lots.get(1).getHoldingCost());
        assertEquals(nums.numOf("2e400"), record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void sameIndexOverflowIsRejectedForTailAndEarlierEntries() {
        for (int sign : new int[] { 1, -1 }) {
            for (boolean laterIndex : new boolean[] { false, true }) {
                BaseTradingRecord record = new BaseTradingRecord();
                Num cost = numFactory.numOf(sign * 1e308);
                record.operate(Trade.buyAt(0, numFactory.one(), numFactory.one()));
                record.recordHoldingCost(5, cost);
                if (laterIndex) {
                    record.recordHoldingCost(6, numFactory.numOf(-sign * 1e308));
                }
                Position before = record.getCurrentPosition();
                List<Trade> trades = record.getTrades();

                assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(5, cost));

                assertSame(trades, record.getTrades());
                Position after = record.getCurrentPosition();
                assertEquals(cost, before.getHoldingCost(5));
                assertEquals(cost, after.getHoldingCost(5));
                assertEquals(laterIndex ? numFactory.zero() : cost, after.getHoldingCost());
                record.operate(fill(ExecutionSide.SELL, numFactory.one(), numFactory.one()));
                assertEquals(laterIndex ? 7 : 6, record.getLastTrade().getIndex());
                assertEquals(laterIndex ? numFactory.zero() : cost, record.getPositions().getFirst().getHoldingCost());
            }
        }
    }

    @Test
    void overflowInLaterLotLeavesEarlierLotsCachesAndWatermarkUnchanged() {
        for (int sign : new int[] { 1, -1 }) {
            BaseTradingRecord record = new BaseTradingRecord();
            record.operate(fill(ExecutionSide.BUY, numFactory.one(), numFactory.one()));
            record.operate(fill(ExecutionSide.SELL, numFactory.one(), numFactory.one()));
            record.operate(fill(ExecutionSide.BUY, numFactory.one(), numFactory.one()));
            record.operate(fill(ExecutionSide.BUY, numFactory.one(), numFactory.three()));
            Num original = numFactory.numOf(sign * 1.6e308);
            record.recordHoldingCost(10, original);

            List<Position> lotsBefore = record.getOpenPositions();
            Num firstShare = numFactory.numOf(sign * 4e307);
            Num lastShare = original.minus(firstShare);
            assertEquals(firstShare, lotsBefore.get(0).getHoldingCost());
            assertEquals(lastShare, lotsBefore.get(1).getHoldingCost());
            Position netBefore = record.getCurrentPosition();
            List<Trade> tradesBefore = record.getTrades();
            List<Position> closedBefore = record.getPositions();

            assertThrows(IllegalArgumentException.class,
                    () -> record.recordHoldingCost(10, numFactory.numOf(sign * 8e307)));

            assertSame(tradesBefore, record.getTrades());
            assertSame(closedBefore, record.getPositions());
            List<Position> lotsAfter = record.getOpenPositions();
            assertEquals(firstShare, lotsBefore.get(0).getHoldingCost());
            assertEquals(lastShare, lotsBefore.get(1).getHoldingCost());
            assertEquals(firstShare, lotsAfter.get(0).getHoldingCost());
            assertEquals(lastShare, lotsAfter.get(1).getHoldingCost());
            assertEquals(netBefore.getHoldingCost(), record.getCurrentPosition().getHoldingCost());
            record.operate(fill(ExecutionSide.SELL, numFactory.one(), numFactory.one()));
            assertEquals(11, record.getLastTrade().getIndex());
            assertEquals(firstShare, record.getPositions().get(1).getHoldingCost());
            assertEquals(lastShare, record.getCurrentPosition().getHoldingCost());
        }
    }

    @Test
    void nonFiniteTotalOpenAmountRejectsSettlementWithoutAdvancingWatermark() {
        BaseTradingRecord record = new BaseTradingRecord();
        Num price = numFactory.numOf(1e-160);
        Num amount = numFactory.numOf(1e308);
        record.operate(fill(ExecutionSide.BUY, price, amount));
        record.operate(fill(ExecutionSide.BUY, price, amount));
        List<Trade> tradesBefore = record.getTrades();

        assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(100, numFactory.one()));

        assertSame(tradesBefore, record.getTrades());
        for (Position position : record.getOpenPositions()) {
            assertEquals(numFactory.zero(), position.getHoldingCost());
        }
        record.operate(fill(ExecutionSide.BUY, price, numFactory.one()));
        assertEquals(2, record.getLastTrade().getIndex());
    }

    @Test
    void aggregateSnapshotOverflowDoesNotBlockTrading() {
        for (int sign : new int[] { 1, -1 }) {
            BaseTradingRecord record = new BaseTradingRecord();
            record.operate(Trade.buyAt(0, numFactory.one(), numFactory.one()));
            record.operate(Trade.buyAt(1, numFactory.one(), numFactory.one()));
            Num cost = numFactory.numOf(sign * 1.6e308);
            record.recordHoldingCost(5, cost);
            record.recordHoldingCost(5, cost);

            List<Position> lots = record.getOpenPositions();
            assertEquals(cost, lots.get(0).getHoldingCost());
            assertEquals(cost, lots.get(1).getHoldingCost());
            assertFalse(Num.isFinite(record.getCurrentPosition().getHoldingCost()));
            assertEquals(cost, record.getOpenPositions().get(0).getHoldingCost());
            assertEquals(cost, record.getOpenPositions().get(1).getHoldingCost());
            record.operate(Trade.buyAt(6, numFactory.one(), numFactory.one()));
            assertEquals(3, record.getOpenPositions().size());
        }
    }

    @Test
    void averageCostMergesKeepPriorSettlementsAndAcceptOutOfOrderIndices() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.AVG_COST,
                new ZeroCostModel(), new ZeroCostModel(), null, null);
        record.operate(Trade.buyAt(0, numFactory.hundred(), numFactory.two()));
        record.recordHoldingCost(3, numFactory.numOf(6));
        record.operate(Trade.buyAt(1, numFactory.hundred(), numFactory.one()));
        record.recordHoldingCost(2, numFactory.numOf(-3));
        record.recordHoldingCost(3, numFactory.three());
        record.operate(Trade.sellAt(4, numFactory.numOf(110), numFactory.one()));
        assertEquals(numFactory.minusOne(), record.getPositions().getFirst().getHoldingCost(2));
        assertEquals(numFactory.two(), record.getPositions().getFirst().getHoldingCost());
        assertEquals(numFactory.numOf(4), record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void recordedHoldingCostsAccumulateInIndexOrder() {
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, numFactory.hundred(), numFactory.one()));
        record.recordHoldingCost(3, numFactory.three());
        record.recordHoldingCost(5, numFactory.numOf(5));
        record.recordHoldingCost(5, numFactory.minusOne());
        record.recordHoldingCost(1, numFactory.one());
        record.recordHoldingCost(2, numFactory.two());
        record.recordHoldingCost(3, numFactory.minusOne());
        record.recordHoldingCost(4, numFactory.numOf(4));

        Position position = record.getCurrentPosition();
        assertEquals(numFactory.zero(), position.getHoldingCost(0));
        assertEquals(numFactory.one(), position.getHoldingCost(1));
        assertEquals(numFactory.three(), position.getHoldingCost(2));
        assertEquals(numFactory.numOf(5), position.getHoldingCost(3));
        assertEquals(numFactory.numOf(9), position.getHoldingCost(4));
        assertEquals(numFactory.numOf(13), position.getHoldingCost(5));
        assertEquals(numFactory.numOf(13), position.getHoldingCost());
    }

    @Test
    void recordedHoldingCostsSupplementTheConfiguredModelAndSurviveRestoration() throws Exception {
        CostModel modeled = new FixedTransactionCostModel(2);
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, new ZeroCostModel(), modeled);
        record.operate(Trade.buyAt(0, numFactory.hundred(), numFactory.three()));
        record.recordHoldingCost(2, numFactory.numOf(6));
        record.operate(Trade.sellAt(3, numFactory.numOf(110), numFactory.one()));
        assertSame(modeled, record.getHoldingCostModel());
        assertEquals(numFactory.numOf(6), record.getPositions().getFirst().getHoldingCost());
        assertEquals(numFactory.numOf(6), record.getCurrentPosition().getHoldingCost());

        BaseTradingRecord restored = restoreRecord(record);
        assertEquals(numFactory.two(), restored.getPositions().getFirst().getHoldingCost());
        assertEquals(numFactory.numOf(4), restored.getCurrentPosition().getHoldingCost());
        restored.rehydrate(modeled);
        assertEquals(numFactory.numOf(6), restored.getPositions().getFirst().getHoldingCost());
        assertEquals(numFactory.numOf(6), restored.getCurrentPosition().getHoldingCost());
        restored.recordHoldingCost(4, numFactory.numOf(-2));
        restored.operate(Trade.sellAt(5, numFactory.numOf(110), numFactory.two()));
        assertEquals(numFactory.numOf(6), restored.getPositions().get(1).getHoldingCost());
    }

    @Test
    void windowProjectionPreservesSettlementsWithoutReadingFutureCosts() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 100, 110, 120, 130, 140)
                .build();
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, series, numFactory.two()));
        record.recordHoldingCost(2, numFactory.numOf(6));
        record.recordHoldingCost(4, numFactory.numOf(-2));
        record.operate(Trade.sellAt(5, series, numFactory.two()));
        NetProfitLossCriterion profit = new NetProfitLossCriterion();
        assertEquals(numFactory.numOf(76), profit.calculate(series, record, AnalysisWindow.barRange(0, 5)));
        AnalysisContext mark = AnalysisContext.defaults().withOpenPositionHandling(OpenPositionHandling.MARK_TO_MARKET);
        assertEquals(numFactory.numOf(34), profit.calculate(series, record, AnalysisWindow.barRange(0, 3), mark));
    }

    @Test
    void recordingErrorsLeaveExistingSettlementsUntouchedAndZeroIsANoOp() {
        BaseTradingRecord record = new BaseTradingRecord();
        record.recordHoldingCost(-1, numFactory.zero());
        assertThrows(NullPointerException.class, () -> record.recordHoldingCost(0, null));
        assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(0, NaN.NaN));
        for (double value : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
            assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(0, DoubleNum.valueOf(value)));
        }
        assertThrows(IllegalStateException.class, () -> record.recordHoldingCost(0, numFactory.one()));
        record.operate(Trade.buyAt(1, numFactory.hundred(), numFactory.one()));
        record.operate(Trade.buyAt(3, numFactory.hundred(), numFactory.one()));
        assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(2, numFactory.numOf(6)));
        assertEquals(numFactory.zero(), record.getCurrentPosition().getHoldingCost());
        record.recordHoldingCost(3, numFactory.numOf(6));
        assertEquals(numFactory.numOf(6), record.getCurrentPosition().getHoldingCost());
    }

    @Test
    void automaticFillIndicesAdvancePastSettlementsForPartialAndFinalExits() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            for (int sign : new int[] { 1, -1 }) {
                BaseTradingRecord record = new BaseTradingRecord();
                record.operate(fill(ExecutionSide.BUY, nums.hundred(), nums.three()));
                record.recordHoldingCost(5, nums.numOf(6 * sign));
                record.operate(fill(ExecutionSide.SELL, nums.numOf(110), nums.one()));
                assertEquals(0, record.getPositions().getFirst().getEntry().getIndex());
                assertEquals(6, record.getPositions().getFirst().getExit().getIndex());
                assertEquals(nums.numOf(2 * sign), record.getPositions().getFirst().getHoldingCost());
                assertEquals(nums.numOf(4 * sign), record.getCurrentPosition().getHoldingCost());
                record.operate(fill(ExecutionSide.SELL, nums.numOf(110), nums.two()));
                assertEquals(7, record.getPositions().get(1).getExit().getIndex());
                assertEquals(nums.numOf(4 * sign), record.getPositions().get(1).getHoldingCost());
                assertEquals(nums.numOf(30 - 6 * sign),
                        record.getPositions().stream().map(Position::getProfit).reduce(nums.zero(), Num::plus));
            }
        }
    }

    @Test
    void settlementsPreserveHigherFillWatermarksAndFailuresDoNotAdvanceThem() {
        for (NumFactory nums : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            NumFactory other = nums instanceof DoubleNumFactory ? DecimalNumFactory.getInstance()
                    : DoubleNumFactory.getInstance();
            BaseTradingRecord record = new BaseTradingRecord();
            record.operate(fill(ExecutionSide.BUY, nums.hundred(), nums.three()));
            record.recordHoldingCost(5, nums.numOf(6));
            assertThrows(IllegalArgumentException.class, () -> record.recordHoldingCost(100, other.one()));
            record.recordHoldingCost(100, nums.zero());
            assertEquals(nums.numOf(6), record.getCurrentPosition().getHoldingCost());
            record.operate(fill(ExecutionSide.SELL, nums.numOf(110), nums.one()));
            assertEquals(6, record.getLastTrade().getIndex());
            record.operate(new TradeFill(10, Instant.EPOCH, nums.numOf(110), nums.one(), nums.zero(),
                    ExecutionSide.SELL, null, null));
            record.recordHoldingCost(7, nums.numOf(-2));
            record.operate(fill(ExecutionSide.SELL, nums.numOf(110), nums.one()));
            assertEquals(11, record.getLastTrade().getIndex());
            assertEquals(nums.zero(), record.getPositions().get(2).getHoldingCost());
            assertEquals(nums.numOf(4),
                    record.getPositions().stream().map(Position::getHoldingCost).reduce(nums.zero(), Num::plus));
        }
    }

    @Test
    void recordsPartialFillsUsingFifo() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.two()));
        record.operate(fill(ExecutionSide.BUY, numFactory.numOf(110), numFactory.one()));
        record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.two()));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(numFactory.hundred(), closed.getEntry().getPricePerAsset());
        assertEquals(numFactory.two(), closed.getEntry().getAmount());
        assertEquals(numFactory.numOf(120), closed.getExit().getPricePerAsset());

        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(numFactory.one(), net.amount());
        assertEquals(numFactory.numOf(110), net.averageEntryPrice());
    }

    @Test
    void recordsShortEntriesAndExits() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.SELL, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.SELL, numFactory.hundred(), numFactory.two()));

        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(ExecutionSide.SELL, net.side());
        assertEquals(numFactory.two(), net.amount());
        assertEquals(numFactory.hundred(), net.averageEntryPrice());

        record.operate(fill(ExecutionSide.BUY, numFactory.numOf(90), numFactory.two()));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(TradeType.SELL, closed.getEntry().getType());
        assertEquals(TradeType.BUY, closed.getExit().getType());
        assertEquals(numFactory.hundred(), closed.getEntry().getPricePerAsset());
        assertEquals(numFactory.numOf(90), closed.getExit().getPricePerAsset());
        assertTrue(record.getOpenPositions().isEmpty());
    }

    @Test
    void enterExitUsesShortStartingType() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.SELL, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        assertTrue(record.enter(0, numFactory.hundred(), numFactory.one()));
        Trade entry = record.getLastEntry();
        assertNotNull(entry);
        assertEquals(TradeType.SELL, entry.getType());

        assertTrue(record.exit(1, numFactory.numOf(90), numFactory.one()));
        Trade exit = record.getLastExit();
        assertNotNull(exit);
        assertEquals(TradeType.BUY, exit.getType());
    }

    @Test
    void operateWithAggregatedTradeReplaysAllFills() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        Trade aggregatedEntry = Trade.fromFills(TradeType.BUY,
                List.of(new TradeFill(4, numFactory.hundred(), numFactory.one()),
                        new TradeFill(5, numFactory.numOf(101), numFactory.two())));

        record.operate(aggregatedEntry);

        assertEquals(2, record.getTrades().size());
        assertEquals(4, record.getTrades().get(0).getIndex());
        assertEquals(5, record.getTrades().get(1).getIndex());
        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(numFactory.three(), net.amount());
        assertEquals(numFactory.numOf(302).dividedBy(numFactory.three()), net.averageEntryPrice());
    }

    @Test
    void operateWithDirectTradeFillsMatchesGroupedTradePath() {
        BaseTradingRecord directFillRecord = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO,
                new ZeroCostModel(), new ZeroCostModel(), null, null);
        BaseTradingRecord groupedTradeRecord = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO,
                new ZeroCostModel(), new ZeroCostModel(), null, null);
        List<TradeFill> entryFills = List.of(
                new TradeFill(4, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                        numFactory.numOf(0.1), ExecutionSide.BUY, "entry-1", "entry-order"),
                new TradeFill(5, Instant.parse("2025-01-01T00:01:00Z"), numFactory.numOf(101), numFactory.two(),
                        numFactory.numOf(0.2), ExecutionSide.BUY, "entry-2", "entry-order"));
        List<TradeFill> exitFills = List.of(
                new TradeFill(8, Instant.parse("2025-01-01T00:02:00Z"), numFactory.numOf(110), numFactory.one(),
                        numFactory.numOf(0.05), ExecutionSide.SELL, "exit-1", "exit-order"),
                new TradeFill(9, Instant.parse("2025-01-01T00:03:00Z"), numFactory.numOf(111), numFactory.two(),
                        numFactory.numOf(0.06), ExecutionSide.SELL, "exit-2", "exit-order"));

        for (TradeFill fill : entryFills) {
            directFillRecord.operate(fill);
        }
        for (TradeFill fill : exitFills) {
            directFillRecord.operate(fill);
        }

        groupedTradeRecord.operate(Trade.fromFills(TradeType.BUY, entryFills));
        groupedTradeRecord.operate(Trade.fromFills(TradeType.SELL, exitFills));

        assertEquals(groupedTradeRecord.getTrades(), directFillRecord.getTrades());
        assertEquals(groupedTradeRecord.getPositions(), directFillRecord.getPositions());
        assertEquals(groupedTradeRecord.getRecordedTotalFees(), directFillRecord.getRecordedTotalFees());
    }

    @Test
    void operatePreservesFillLevelMetadataWhenPresent() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        Instant firstFillTime = Instant.parse("2025-01-01T00:00:00Z");
        Instant secondFillTime = Instant.parse("2025-01-01T00:01:00Z");
        Trade aggregatedEntry = Trade.fromFills(TradeType.BUY,
                List.of(new TradeFill(4, firstFillTime, numFactory.hundred(), numFactory.one(), numFactory.numOf(0.1),
                        ExecutionSide.BUY, "order-1", "corr-1"),
                        new TradeFill(5, secondFillTime, numFactory.numOf(101), numFactory.two(), numFactory.numOf(0.2),
                                ExecutionSide.BUY, "order-2", "corr-2")));

        record.operate(aggregatedEntry);

        List<Trade> trades = record.getTrades();
        assertEquals(2, trades.size());
        assertEquals(firstFillTime, trades.get(0).getTime());
        assertEquals(secondFillTime, trades.get(1).getTime());
        assertEquals("order-1", trades.get(0).getOrderId());
        assertEquals("order-2", trades.get(1).getOrderId());
        assertEquals("corr-1", trades.get(0).getCorrelationId());
        assertEquals("corr-2", trades.get(1).getCorrelationId());
        assertEquals(numFactory.numOf(0.30000000000000004), record.getRecordedTotalFees());
    }

    @Test
    void operateFallsBackToTradeMetadataWhenFillMetadataMissing() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        Instant tradeTime = Instant.parse("2025-01-01T00:05:00Z");
        List<TradeFill> fills = List.of(
                new TradeFill(4, null, numFactory.hundred(), numFactory.one(), numFactory.numOf(0.1), null, null, null),
                new TradeFill(5, null, numFactory.numOf(101), numFactory.two(), numFactory.numOf(0.2), null, null,
                        null));
        Trade aggregatedEntry = tradeViewWithFills(TradeType.BUY, tradeTime, "trade-order", "trade-correlation", fills);

        record.operate(aggregatedEntry);

        List<Trade> trades = record.getTrades();
        assertEquals(2, trades.size());
        assertEquals(tradeTime, trades.get(0).getTime());
        assertEquals(tradeTime, trades.get(1).getTime());
        assertEquals("trade-order", trades.get(0).getOrderId());
        assertEquals("trade-order", trades.get(1).getOrderId());
        assertEquals("trade-correlation", trades.get(0).getCorrelationId());
        assertEquals("trade-correlation", trades.get(1).getCorrelationId());
        assertEquals(TradeType.BUY, trades.get(0).getType());
        assertEquals(TradeType.BUY, trades.get(1).getType());
    }

    @Test
    void operatePreservesMissingTimeAsNullAndNullIds() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        List<TradeFill> fills = List.of(new TradeFill(4, numFactory.hundred(), numFactory.one()),
                new TradeFill(5, numFactory.numOf(101), numFactory.two()));
        Trade aggregatedEntry = tradeViewWithFills(TradeType.BUY, null, null, null, fills);

        record.operate(aggregatedEntry);

        List<Trade> trades = record.getTrades();
        assertEquals(2, trades.size());
        assertNull(trades.get(0).getTime());
        assertNull(trades.get(1).getTime());
        assertNull(trades.get(0).getOrderId());
        assertNull(trades.get(1).getOrderId());
        assertNull(trades.get(0).getCorrelationId());
        assertNull(trades.get(1).getCorrelationId());
    }

    @Test
    void operateWithOppositeTypeOpensPositionWhenNoLotsOpen() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        Trade exitTradeWithoutEntry = Trade.fromFills(TradeType.SELL,
                List.of(new TradeFill(1, numFactory.hundred(), numFactory.one())));

        record.operate(exitTradeWithoutEntry);

        assertFalse(record.isClosed());
        assertEquals(TradeType.SELL, record.getLastTrade().getType());
        assertEquals(ExecutionSide.SELL, record.getCurrentPosition().side());
    }

    @Test
    void shortCriteriaMatchBaseTradingRecord() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 90, 100, 110).build();
        TradingRecord baseRecord = buildBaseShortRecord(series);
        TradingRecord liveRecord = buildLiveShortRecord(series);

        assertParity(new NetProfitCriterion(), series, baseRecord, liveRecord);
        assertParity(new GrossProfitCriterion(), series, baseRecord, liveRecord);
        assertParity(new GrossLossCriterion(), series, baseRecord, liveRecord);
        assertParity(new GrossProfitLossRatioCriterion(), series, baseRecord, liveRecord);
        assertParity(new NetProfitLossRatioCriterion(), series, baseRecord, liveRecord);
        assertParity(new NetReturnCriterion(), series, baseRecord, liveRecord);
        assertParity(new GrossReturnCriterion(), series, baseRecord, liveRecord);
        assertParity(new NumberOfPositionsCriterion(), series, baseRecord, liveRecord);
        assertParity(new NumberOfWinningPositionsCriterion(), series, baseRecord, liveRecord);
        assertParity(new NumberOfLosingPositionsCriterion(), series, baseRecord, liveRecord);
        assertParity(new PositionsRatioCriterion(AnalysisCriterion.PositionFilter.PROFIT), series, baseRecord,
                liveRecord);
        assertParity(new ExpectancyCriterion(), series, baseRecord, liveRecord);
        assertParity(new SqnCriterion(), series, baseRecord, liveRecord);
        assertParity(new VarianceCriterion(new NetProfitCriterion()), series, baseRecord, liveRecord);
    }

    @Test
    void recordsPartialFillsUsingLifo() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.LIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.two()));
        record.operate(fill(ExecutionSide.BUY, numFactory.numOf(110), numFactory.one()));
        record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one()));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(numFactory.numOf(110), closed.getEntry().getPricePerAsset());
        assertEquals(numFactory.one(), closed.getEntry().getAmount());
    }

    @Test
    void recordsAvgCostForMergedEntries() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.AVG_COST,
                new ZeroCostModel(), new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.two()));
        record.operate(fill(ExecutionSide.BUY, numFactory.numOf(110), numFactory.two()));
        record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one()));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(numFactory.numOf(105), closed.getEntry().getPricePerAsset());
        assertEquals(numFactory.one(), closed.getEntry().getAmount());

        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(numFactory.three(), net.amount());
        assertEquals(numFactory.numOf(105), net.averageEntryPrice());
        assertEquals(1, record.getOpenPositions().size());
    }

    @Test
    void recordsSpecificIdExitAgainstMatchingLot() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.SPECIFIC_ID,
                new ZeroCostModel(), new ZeroCostModel(), null, null);

        record.operate(fillWithIds(ExecutionSide.BUY, numFactory.hundred(), numFactory.one(), "order-1", "corr-1"));
        record.operate(fillWithIds(ExecutionSide.BUY, numFactory.numOf(110), numFactory.one(), "order-2", "corr-2"));
        record.operate(fillWithIds(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one(), null, "corr-2"));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(numFactory.numOf(110), closed.getEntry().getPricePerAsset());
    }

    @Test
    void rejectsSpecificIdExitWithoutIdentifier() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.SPECIFIC_ID,
                new ZeroCostModel(), new ZeroCostModel(), null, null);

        record.operate(fillWithIds(ExecutionSide.BUY, numFactory.hundred(), numFactory.one(), "order-1", "corr-1"));

        assertThrows(IllegalStateException.class,
                () -> record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one())));
    }

    @Test
    void rejectsSpecificIdExitWithoutMatchingLot() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.SPECIFIC_ID,
                new ZeroCostModel(), new ZeroCostModel(), null, null);

        record.operate(fillWithIds(ExecutionSide.BUY, numFactory.hundred(), numFactory.one(), "order-1", "corr-1"));

        assertThrows(IllegalStateException.class, () -> record
                .operate(fillWithIds(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one(), null, "corr-2")));
    }

    @Test
    void rejectsSpecificIdExitExceedingLotAmount() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.SPECIFIC_ID,
                new ZeroCostModel(), new ZeroCostModel(), null, null);

        record.operate(fillWithIds(ExecutionSide.BUY, numFactory.hundred(), numFactory.one(), "order-1", "corr-1"));

        assertThrows(IllegalArgumentException.class, () -> record
                .operate(fillWithIds(ExecutionSide.SELL, numFactory.numOf(120), numFactory.two(), null, "corr-1")));
    }

    @Test
    void splitsLotWhenExitIsPartial() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.three()));
        record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one()));

        List<Position> positions = record.getPositions();
        assertEquals(1, positions.size());
        Position closed = positions.get(0);
        assertEquals(numFactory.one(), closed.getEntry().getAmount());
        assertEquals(numFactory.hundred(), closed.getEntry().getPricePerAsset());

        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(numFactory.two(), net.amount());
        assertEquals(numFactory.hundred(), net.averageEntryPrice());
    }

    @Test
    void rejectsExitExceedingOpenLots() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.one()));

        assertThrows(IllegalArgumentException.class,
                () -> record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.two())));
    }

    @Test
    void snapshotCollectionsAreImmutable() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.one()));
        List<Position> openPositions = record.getOpenPositions();
        assertThrows(UnsupportedOperationException.class, () -> openPositions.add(null));
    }

    @Test
    void openPositionsReturnDefensiveCopies() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                numFactory.zero(), ExecutionSide.BUY, null, null));

        Position first = record.getOpenPositions().getFirst();
        Position second = record.getOpenPositions().getFirst();

        assertNotSame(first, second);
        assertEquals(first.getEntry().getIndex(), second.getEntry().getIndex());
        assertEquals(first.getEntry().getAmount(), second.getEntry().getAmount());
    }

    @Test
    void ordersTradesByIndexThenFillSequence() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                numFactory.zero(), ExecutionSide.BUY, null, null));
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                numFactory.zero(), ExecutionSide.BUY, null, null));
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:02Z"), numFactory.numOf(120), numFactory.two(),
                numFactory.zero(), ExecutionSide.SELL, null, null));

        List<Trade> trades = record.getTrades();
        assertEquals(4, trades.size());
        assertEquals(TradeType.BUY, trades.get(0).getType());
        assertEquals(TradeType.BUY, trades.get(1).getType());
        assertEquals(TradeType.SELL, trades.get(2).getType());
        assertEquals(TradeType.SELL, trades.get(3).getType());
    }

    @Test
    void aggregatesFeesInOpenPosition() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                numFactory.numOf(0.1), ExecutionSide.BUY, null, null));
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                numFactory.numOf(0.2), ExecutionSide.BUY, null, null));

        Position net = record.getCurrentPosition();
        assertNotNull(net);
        assertEquals(numFactory.numOf(0.30000000000000004), net.totalFees());
    }

    @Test
    void currentPositionViewPreservesRecordedEntryFees() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                numFactory.numOf(0.1), ExecutionSide.BUY, null, null));
        record.operate(new BaseTrade(1, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                numFactory.numOf(0.2), ExecutionSide.BUY, null, null));

        Position currentPosition = record.getCurrentPosition();

        assertTrue(currentPosition.isOpened());
        assertEquals(numFactory.numOf(0.30000000000000004), currentPosition.getEntry().getCost());
    }

    @Test
    void currentPositionViewPreservesModeledEntryFees() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        CostModel transactionCost = new FixedTransactionCostModel(1d);
        Trade aggregatedEntry = Trade.fromFills(TradeType.BUY,
                List.of(new TradeFill(0, numFactory.hundred(), numFactory.one()),
                        new TradeFill(1, numFactory.numOf(110), numFactory.one())),
                transactionCost);

        record.operate(aggregatedEntry);

        Position currentPosition = record.getCurrentPosition();
        assertTrue(currentPosition.isOpened());
        assertEquals(numFactory.one(), currentPosition.getEntry().getCost());
        assertEquals(numFactory.numOf(105.5), currentPosition.getEntry().getNetPrice());
        assertEquals(numFactory.one(), record.getRecordedTotalFees());
    }

    @Test
    void aggregatesTotalFeesAcrossFills() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);

        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                numFactory.numOf(0.1), ExecutionSide.BUY, null, null));
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                numFactory.numOf(0.2), ExecutionSide.SELL, null, null));

        assertEquals(numFactory.numOf(0.30000000000000004), record.getTotalFees());
    }

    @Test
    void rejectsInvalidFillAmounts() {
        BaseTradingRecord record = new BaseTradingRecord();
        assertThrows(IllegalArgumentException.class,
                () -> record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.zero())));
    }

    @Test
    void rejectsNegativeFillAmounts() {
        BaseTradingRecord record = new BaseTradingRecord();
        assertThrows(IllegalArgumentException.class,
                () -> record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.minusOne())));
    }

    @Test
    void rejectsNegativeExecutionFillAmounts() {
        BaseTradingRecord record = new BaseTradingRecord();
        assertThrows(IllegalArgumentException.class, () -> record
                .operate(new TradeFill(0, null, numFactory.hundred(), numFactory.minusOne(), ExecutionSide.BUY)));
    }

    @Test
    void normalizesNegativeSyntheticAmountsToMagnitudes() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.SELL, new ZeroCostModel(), new ZeroCostModel());

        record.enter(0, numFactory.hundred(), numFactory.minusOne());

        assertEquals(numFactory.one(), record.getCurrentPosition().getEntry().getAmount());
    }

    @Test
    void defaultEnterAndOperateUseUnitAmountWhenAmountIsNaN() {
        BaseTradingRecord record = new BaseTradingRecord();

        assertTrue(record.enter(0));
        assertFalse(record.isClosed());
        assertEquals(numFactory.one(), record.getCurrentPosition().getEntry().getAmount());

        record.operate(1);
        assertTrue(record.isClosed());
        assertEquals(1, record.getPositionCount());
    }

    @Test
    void firstFillCanOpenShortWhenStartingTypeIsBuy() {
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(fill(ExecutionSide.SELL, numFactory.hundred(), numFactory.one()));
        assertEquals(TradeType.SELL, record.getLastTrade().getType());
        assertFalse(record.isClosed());
    }

    @Test
    void lastEntryAndExitTrackReversalTradesInsteadOfStartingTypeBuckets() {
        Trade longEntry = Trade.buyAt(0, numFactory.hundred(), numFactory.one());
        Trade longExit = Trade.sellAt(1, numFactory.numOf(110), numFactory.one());
        Trade shortEntry = Trade.sellAt(2, numFactory.numOf(105), numFactory.one());
        BaseTradingRecord record = new BaseTradingRecord(longEntry, longExit, shortEntry);

        Trade lastEntry = record.getLastEntry();
        Trade lastExit = record.getLastExit();

        assertNotNull(lastEntry);
        assertEquals(shortEntry.getType(), lastEntry.getType());
        assertEquals(shortEntry.getIndex(), lastEntry.getIndex());
        assertEquals(shortEntry.getPricePerAsset(), lastEntry.getPricePerAsset());
        assertEquals(shortEntry.getAmount(), lastEntry.getAmount());

        assertNotNull(lastExit);
        assertEquals(longExit.getType(), lastExit.getType());
        assertEquals(longExit.getIndex(), lastExit.getIndex());
        assertEquals(longExit.getPricePerAsset(), lastExit.getPricePerAsset());
        assertEquals(longExit.getAmount(), lastExit.getAmount());
    }

    @Test
    void operateFillRejectsNanPrice() {
        BaseTradingRecord record = new BaseTradingRecord();

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> record.operate(fill(ExecutionSide.BUY, NaN.NaN, numFactory.one())));

        assertEquals("fill price must be set", exception.getMessage());
    }

    @Test
    void normalizesNaNFeeToZero() {
        BaseTradingRecord record = new BaseTradingRecord();

        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                NaN.NaN, ExecutionSide.BUY, null, null));

        assertEquals(numFactory.zero(), record.getRecordedTotalFees());
        assertEquals(numFactory.zero(), record.getLastTrade().getCost());
    }

    @Test
    void recordsTradeInterfaceFillsAndAutoIndexes() {
        BaseTradingRecord record = new BaseTradingRecord();
        Trade entry = tradeView(-1, TradeType.BUY, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(),
                numFactory.one(), null, "order-1", "corr-1");
        Trade exit = tradeView(-1, TradeType.SELL, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(120),
                numFactory.one(), null, "order-1", "corr-1");

        record.operate(entry);
        record.operate(exit);

        List<Trade> trades = record.getTrades();
        assertEquals(2, trades.size());
        assertEquals(0, trades.get(0).getIndex());
        assertEquals(1, trades.get(1).getIndex());
        assertEquals(numFactory.zero(), record.getRecordedTotalFees());
        assertEquals(1, record.getPositions().size());
    }

    @Test
    void operateAcceptsTradeInterfaceEntriesAndExitsWithNullFeeAndTime() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        Trade entry = tradeView(-1, TradeType.BUY, null, numFactory.hundred(), numFactory.one(), null, "order-1",
                "corr-1");
        Trade exit = tradeView(-1, TradeType.SELL, null, numFactory.numOf(120), numFactory.one(), null, "order-1",
                "corr-1");

        record.operate(entry);
        record.operate(exit);

        assertEquals(1, record.getPositions().size());
        Position position = record.getPositions().getFirst();
        assertEquals(0, position.getEntry().getIndex());
        assertEquals(1, position.getExit().getIndex());
        assertNull(position.getEntry().getTime());
        assertNull(position.getExit().getTime());
        assertEquals(numFactory.zero(), position.getEntry().getCost());
        assertEquals(numFactory.zero(), position.getExit().getCost());
    }

    @Test
    void avgCostLotsKeepUnknownEntryTimeUnknown() {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.AVG_COST,
                new ZeroCostModel(), new ZeroCostModel(), null, null);
        Trade firstEntry = tradeView(-1, TradeType.BUY, null, numFactory.hundred(), numFactory.one(), numFactory.zero(),
                null, null);
        Trade secondEntry = tradeView(-1, TradeType.BUY, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(101),
                numFactory.one(), numFactory.zero(), null, null);

        record.operate(firstEntry);
        record.operate(secondEntry);

        assertNull(record.getCurrentPosition().getEntry().getTime());
        assertNull(record.getOpenPositions().getFirst().getEntry().getTime());
    }

    @Test
    void operateRejectsNanFillPrice() {
        BaseTradingRecord record = new BaseTradingRecord();
        Trade invalidTrade = tradeView(3, TradeType.BUY, null, NaN.NaN, numFactory.one(), numFactory.zero(), null,
                null);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> record.operate(invalidTrade));

        assertEquals("Fill price must be set", exception.getMessage());
    }

    @Test
    void operateTradeRejectsExitAmountGreaterThanOpenPosition() {
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(0, numFactory.hundred(), numFactory.one());

        Trade oversizedExit = Trade.fromFills(TradeType.SELL,
                List.of(new TradeFill(1, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                        numFactory.zero(), ExecutionSide.SELL, null, null),
                        new TradeFill(2, Instant.parse("2025-01-01T00:00:02Z"), numFactory.numOf(111), numFactory.one(),
                                numFactory.zero(), ExecutionSide.SELL, null, null)));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> record.operate(oversizedExit));

        assertTrue(exception.getMessage().contains("Exit amount"));
        assertEquals(1, record.getTrades().size());
        assertTrue(record.getCurrentPosition().isOpened());
        assertEquals(numFactory.one(), record.getCurrentPosition().getEntry().getAmount());
        assertTrue(record.getPositions().isEmpty());
    }

    @Test
    void operateTradeAutoAssignsMissingFillIndices() {
        BaseTradingRecord record = new BaseTradingRecord();
        Trade fillBackedTrade = Trade.fromFills(TradeType.BUY,
                List.of(new TradeFill(-1, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.one(),
                        numFactory.zero(), ExecutionSide.BUY, "order-1", "corr-1")));

        record.operate(fillBackedTrade);

        Trade recordedTrade = record.getLastTrade();
        assertEquals(0, recordedTrade.getIndex());
        assertEquals(0, recordedTrade.getFills().getFirst().index());
        assertEquals("order-1", recordedTrade.getOrderId());
        assertEquals("corr-1", recordedTrade.getCorrelationId());
    }

    @Test
    void cachesTradesAndInvalidatesOnUpdate() {
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.one()));
        List<Trade> first = record.getTrades();
        List<Trade> second = record.getTrades();
        assertSame(first, second);

        record.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one()));
        List<Trade> third = record.getTrades();
        assertNotSame(first, third);
        assertEquals(2, third.size());
    }

    @Test
    void initializesCoreSafelyUnderConcurrentAccess() throws Exception {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);
        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicReference<Throwable> error = new AtomicReference<>();

        executor.execute(() -> {
            try {
                startLatch.await(2, TimeUnit.SECONDS);
                assertNotNull(record.getOpenPositions());
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            } finally {
                doneLatch.countDown();
            }
        });
        executor.execute(() -> {
            try {
                startLatch.countDown();
                assertNotNull(record.getTotalFees());
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            } finally {
                doneLatch.countDown();
            }
        });

        try {
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdown();
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
            }
        }
        if (failed.get()) {
            throw new AssertionError("Concurrent core initialization failed", error.get());
        }
    }

    @Test
    void supportsConcurrentReadsDuringWrites() throws Exception {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);
        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicReference<Throwable> error = new AtomicReference<>();

        executor.execute(() -> {
            try {
                startLatch.await(2, TimeUnit.SECONDS);
                for (int i = 0; i < 50; i++) {
                    record.operate(fill(ExecutionSide.BUY, numFactory.hundred(), numFactory.one()));
                    record.operate(fill(ExecutionSide.SELL, numFactory.numOf(110), numFactory.one()));
                }
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            } finally {
                doneLatch.countDown();
            }
        });
        executor.execute(() -> {
            try {
                startLatch.countDown();
                for (int i = 0; i < 50; i++) {
                    assertNotNull(record.getOpenPositions());
                }
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            } finally {
                doneLatch.countDown();
            }
        });

        try {
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdown();
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
            }
        }
        if (failed.get()) {
            throw new AssertionError("Concurrent access failed", error.get());
        }
    }

    @Test
    void supportsRecordSerializationRoundTrip() throws Exception {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(), numFactory.two(),
                numFactory.numOf(0.1), ExecutionSide.BUY, "order-1", "corr-1"));
        record.operate(new BaseTrade(1, Instant.parse("2025-01-01T00:00:01Z"), numFactory.numOf(110), numFactory.one(),
                numFactory.numOf(0.05), ExecutionSide.SELL, null, "corr-1"));
        record.operate(new BaseTrade(2, Instant.parse("2025-01-01T00:00:02Z"), numFactory.numOf(120), numFactory.one(),
                numFactory.numOf(0.2), ExecutionSide.BUY, "order-2", "corr-2"));

        byte[] data;
        try (var output = new ByteArrayOutputStream(); var objectOutput = new ObjectOutputStream(output)) {
            objectOutput.writeObject(record);
            objectOutput.flush();
            data = output.toByteArray();
        }

        try (var input = new ByteArrayInputStream(data); var objectInput = new ObjectInputStream(input)) {
            BaseTradingRecord rehydrated = (BaseTradingRecord) objectInput.readObject();

            List<Position> closed = rehydrated.getPositions();
            assertEquals(1, closed.size());
            assertEquals(numFactory.one(), closed.getFirst().getEntry().getAmount());
            assertEquals(numFactory.numOf(0.05), closed.getFirst().getEntry().getCost());

            List<Position> openPositions = rehydrated.getOpenPositions();
            assertEquals(2, openPositions.size());
            assertEquals("order-1", openPositions.getFirst().getEntry().getOrderId());
            assertEquals("corr-1", openPositions.getFirst().getEntry().getCorrelationId());
            assertEquals(numFactory.numOf(0.05), openPositions.getFirst().getEntry().getCost());
            assertEquals("order-2", openPositions.get(1).getEntry().getOrderId());
            assertEquals("corr-2", openPositions.get(1).getEntry().getCorrelationId());

            rehydrated.operate(fill(ExecutionSide.SELL, numFactory.numOf(120), numFactory.one()));
            assertEquals(2, rehydrated.getPositions().size());
            assertNotNull(rehydrated.getPositions().getFirst().getTransactionCostModel());
            assertNotNull(rehydrated.getPositions().getFirst().getHoldingCostModel());
        }
    }

    @Test
    void tradeFillIndexIsAppliedConsistentlyWithLiveFill() {
        BaseTradingRecord liveFillRecord = new BaseTradingRecord();
        BaseTradingRecord genericFillRecord = new BaseTradingRecord();

        BaseTrade liveFill = new BaseTrade(42, Instant.parse("2025-01-01T00:00:00Z"), numFactory.hundred(),
                numFactory.one(), numFactory.zero(), ExecutionSide.BUY, "live-order", "live-correlation");
        TradeFill genericFill = fillContract(42, ExecutionSide.BUY, numFactory.hundred(), numFactory.one(),
                "generic-order", "generic-correlation");

        liveFillRecord.operate(liveFill);
        genericFillRecord.operate(genericFill);

        assertEquals(42, liveFillRecord.getLastTrade().getIndex());
        assertEquals(42, genericFillRecord.getLastTrade().getIndex());
    }

    @Test
    void tradeFillWithoutIndexUsesAutoIncrementedIndex() {
        BaseTradingRecord record = new BaseTradingRecord();

        record.operate(fillContract(-1, ExecutionSide.BUY, numFactory.hundred(), numFactory.one(), "order-1",
                "generic-correlation-1"));
        record.operate(fillContract(-1, ExecutionSide.BUY, numFactory.numOf(101), numFactory.one(), "order-2",
                "generic-correlation-2"));

        List<Trade> trades = record.getTrades();
        assertEquals(2, trades.size());
        assertEquals(0, trades.get(0).getIndex());
        assertEquals(1, trades.get(1).getIndex());
    }

    @Test
    void toStringSupportsDecimalNumValues() {
        NumFactory decimalFactory = DecimalNumFactory.getInstance();
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(new BaseTrade(0, Instant.parse("2025-01-01T00:00:00Z"), decimalFactory.hundred(),
                decimalFactory.one(), decimalFactory.zero(), ExecutionSide.BUY, "order-1", "corr-1"));

        String recordJson = record.toString();
        String openPositionJson = record.getCurrentPosition().toString();
        String openEntryJson = record.getOpenPositions().getFirst().getEntry().toString();

        assertTrue(recordJson.contains("\"tradeCount\":1"));
        assertTrue(openPositionJson.contains("\"side\":\"BUY\""));
        assertTrue(openEntryJson.contains("\"index\":0"));
    }

    private TradeFill fill(ExecutionSide side, Num price, Num amount) {
        return new TradeFill(-1, Instant.parse("2025-01-01T00:00:00Z"), price, amount, null, side, null, null);
    }

    private TradeFill fill(int index, ExecutionSide side, Num price) {
        return new TradeFill(index, Instant.EPOCH, price, numFactory.one(), numFactory.zero(), side, null, null);
    }

    private TradeFill fillWithIds(ExecutionSide side, Num price, Num amount, String orderId, String correlationId) {
        return new TradeFill(-1, Instant.parse("2025-01-01T00:00:00Z"), price, amount, null, side, orderId,
                correlationId);
    }

    private TradeFill fillContract(int index, ExecutionSide side, Num price, Num amount, String orderId,
            String correlationId) {
        return new TradeFill(index, Instant.parse("2025-01-01T00:00:00Z"), price, amount, numFactory.zero(), side,
                orderId, correlationId);
    }

    private Trade tradeView(int index, TradeType type, Instant time, Num price, Num amount, Num cost, String orderId,
            String correlationId) {
        return new Trade() {
            @Override
            public TradeType getType() {
                return type;
            }

            @Override
            public int getIndex() {
                return index;
            }

            @Override
            public Num getPricePerAsset() {
                return price;
            }

            @Override
            public Num getNetPrice() {
                return price;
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
                return new ZeroCostModel();
            }

            @Override
            public Instant getTime() {
                return time;
            }

            @Override
            public String getOrderId() {
                return orderId;
            }

            @Override
            public String getCorrelationId() {
                return correlationId;
            }
        };
    }

    private Trade tradeViewWithFills(TradeType type, Instant time, String orderId, String correlationId,
            List<TradeFill> fills) {
        Trade aggregatedTrade = Trade.fromFills(type, fills);
        return new Trade() {
            @Override
            public TradeType getType() {
                return type;
            }

            @Override
            public int getIndex() {
                return aggregatedTrade.getIndex();
            }

            @Override
            public Num getPricePerAsset() {
                return aggregatedTrade.getPricePerAsset();
            }

            @Override
            public Num getNetPrice() {
                return aggregatedTrade.getNetPrice();
            }

            @Override
            public Num getAmount() {
                return aggregatedTrade.getAmount();
            }

            @Override
            public Num getCost() {
                return aggregatedTrade.getCost();
            }

            @Override
            public CostModel getCostModel() {
                return aggregatedTrade.getCostModel();
            }

            @Override
            public Instant getTime() {
                return time;
            }

            @Override
            public String getOrderId() {
                return orderId;
            }

            @Override
            public String getCorrelationId() {
                return correlationId;
            }

            @Override
            public List<TradeFill> getFills() {
                return fills;
            }
        };
    }

    private TradingRecord buildBaseShortRecord(BarSeries series) {
        TradingRecord record = new BaseTradingRecord(TradeType.SELL, new ZeroCostModel(), new ZeroCostModel());
        record.enter(0, series.getBar(0).getClosePrice(), numFactory.one());
        record.exit(1, series.getBar(1).getClosePrice(), numFactory.one());
        record.enter(2, series.getBar(2).getClosePrice(), numFactory.one());
        record.exit(3, series.getBar(3).getClosePrice(), numFactory.one());
        return record;
    }

    private TradingRecord buildLiveShortRecord(BarSeries series) {
        BaseTradingRecord record = new BaseTradingRecord(TradeType.SELL, ExecutionMatchPolicy.FIFO, new ZeroCostModel(),
                new ZeroCostModel(), null, null);
        record.operate(fill(0, ExecutionSide.SELL, series.getBar(0).getClosePrice()));
        record.operate(fill(1, ExecutionSide.BUY, series.getBar(1).getClosePrice()));
        record.operate(fill(2, ExecutionSide.SELL, series.getBar(2).getClosePrice()));
        record.operate(fill(3, ExecutionSide.BUY, series.getBar(3).getClosePrice()));
        return record;
    }

    @Test
    public void getEndIndexKeepsLogicalBoundDespiteAddressableTrailingExit() {
        BarSeries series = ConstrainedSeriesSupport.trailingConstrainedSeries("trailing-exit", numFactory, 1, 10d, 20d,
                30d);
        TradingRecord tradingRecord = new BaseTradingRecord(Trade.buyAt(1, series), Trade.sellAt(2, series));

        assertEquals(1, tradingRecord.getEndIndex(series));
    }

    @Test
    public void getEndIndexDoesNotExtendToAnInactiveExplicitRawBound() {
        BarSeries series = ConstrainedSeriesSupport.trailingConstrainedSeries("inactive-raw-end", numFactory, 1, 10d,
                20d, 30d);
        TradingRecord tradingRecord = new BaseTradingRecord(TradeType.BUY, 0, 2, null, null);

        assertEquals(1, tradingRecord.getEndIndex(series));
    }

    @Test
    public void getContainedPositionsKeepsOnlyPositionsEnteredAndExitedWithinBounds() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 100, 110, 100, 120, 100, 95, 100, 110, 130)
                .build();
        TradingRecord bounded = new BaseTradingRecord(TradeType.BUY, 2, 8, new ZeroCostModel(), new ZeroCostModel());
        TradingRecord unbounded = new BaseTradingRecord(TradeType.BUY, new ZeroCostModel(), new ZeroCostModel());
        for (TradingRecord record : List.of(bounded, unbounded)) {
            record.enter(0, numFactory.hundred(), numFactory.one());
            record.exit(2, numFactory.numOf(110), numFactory.one());
            record.enter(2, numFactory.numOf(110), numFactory.one());
            record.exit(8, numFactory.hundred(), numFactory.one());
            record.enter(8, numFactory.hundred(), numFactory.one());
            record.exit(9, numFactory.numOf(130), numFactory.one());
        }

        // Entered before the start or exited after the end: not contained.
        List<Position> contained = bounded.getContainedPositions(series);
        assertEquals(1, contained.size());
        assertEquals(2, contained.get(0).getEntry().getIndex());
        assertEquals(8, contained.get(0).getExit().getIndex());
        assertSame(unbounded.getPositions(), unbounded.getContainedPositions(series));
    }

    @Test
    public void getContainedPositionsExcludesPartialExitsAfterTheEnd() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 100, 100, 100, 100, 100, 100, 100, 110, 120)
                .build();
        TradingRecord record = new BaseTradingRecord(TradeType.BUY, 2, 7, new ZeroCostModel(), new ZeroCostModel());
        record.operate(Trade.buyAt(3, series, numFactory.two()));
        record.operate(Trade.sellAt(5, series, numFactory.one()));
        record.operate(Trade.sellAt(8, series, numFactory.one()));

        List<Position> contained = record.getContainedPositions(series);
        assertEquals(1, contained.size());
        assertEquals(5, contained.get(0).getExit().getIndex());
    }

    private void assertParity(AnalysisCriterion criterion, BarSeries series, TradingRecord baseRecord,
            TradingRecord liveRecord) {
        assertEquals(criterion.calculate(series, baseRecord), criterion.calculate(series, liveRecord),
                criterion.getClass().getSimpleName());
    }

    @Test
    public void deserializationRejectsInvalidRecordState() {
        Object positionBook = new SerializedPositionBookState(TradeType.BUY, ExecutionMatchPolicy.FIFO,
                new ArrayDeque<>(), new ArrayList<>());

        assertRestoreRejected("startingType must not be null",
                new SerializedRecordState(null, ExecutionMatchPolicy.FIFO, positionBook, 0, 0L));
        assertRestoreRejected("matchPolicy must not be null",
                new SerializedRecordState(TradeType.BUY, null, positionBook, 0, 0L));
        assertRestoreRejected("positionBook must not be null",
                new SerializedRecordState(TradeType.BUY, ExecutionMatchPolicy.FIFO, null, 0, 0L));
        assertRestoreRejected("nextTradeIndex must be >= 0",
                new SerializedRecordState(TradeType.BUY, ExecutionMatchPolicy.FIFO, positionBook, -1, 0L));
        assertRestoreRejected("nextSequence must be >= 0",
                new SerializedRecordState(TradeType.BUY, ExecutionMatchPolicy.FIFO, positionBook, 0, -1L));
    }

    @Test
    public void deserializationRejectsInvalidPositionBookState() {
        Object openLots = new ArrayDeque<>();
        Object closedPositions = new ArrayList<>();

        assertPositionBookRejected("PositionBook.startingType must not be null",
                new SerializedPositionBookState(null, ExecutionMatchPolicy.FIFO, openLots, closedPositions));
        assertPositionBookRejected("PositionBook.matchPolicy must not be null",
                new SerializedPositionBookState(TradeType.BUY, null, openLots, closedPositions));
        assertPositionBookRejected("PositionBook.openLots must not be null",
                new SerializedPositionBookState(TradeType.BUY, ExecutionMatchPolicy.FIFO, null, closedPositions));
        assertPositionBookRejected("PositionBook.closedPositions must not be null",
                new SerializedPositionBookState(TradeType.BUY, ExecutionMatchPolicy.FIFO, openLots, null));
    }

    @Test
    public void deserializationKeepsEmptyRunWindow() throws Exception {
        // Non-overlapping BarSeriesManager windows yield startIndex > endIndex.
        BaseTradingRecord record = new BaseTradingRecord(TradeType.BUY, 10, 3, null, null);

        BaseTradingRecord restored = restoreRecord(record);

        assertEquals(10, restored.getStartIndex().intValue());
        assertEquals(3, restored.getEndIndex().intValue());
    }

    private static void assertRestoreRejected(String expectedMessage, Object state) {
        InvalidObjectException exception = assertThrows(InvalidObjectException.class, () -> restoreRecord(state));
        assertEquals(expectedMessage, exception.getMessage());
    }

    private static void assertPositionBookRejected(String expectedMessage, Object positionBook) {
        assertRestoreRejected(expectedMessage,
                new SerializedRecordState(TradeType.BUY, ExecutionMatchPolicy.FIFO, positionBook, 0, 0L));
    }

    private static BaseTradingRecord restoreRecord(Object state) throws Exception {
        ObjectStreamClass recordDescriptor = ObjectStreamClass.lookup(BaseTradingRecord.class);
        Class<?> positionBookType = recordDescriptor.getField("positionBook").getType();
        ObjectStreamClass positionBookDescriptor = ObjectStreamClass.lookup(positionBookType);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(state);
        }
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())) {
            @Override
            protected ObjectStreamClass readClassDescriptor() throws IOException, ClassNotFoundException {
                ObjectStreamClass descriptor = super.readClassDescriptor();
                if (descriptor.getName().equals(SerializedRecordState.class.getName())) {
                    return recordDescriptor;
                }
                if (descriptor.getName().equals(SerializedPositionBookState.class.getName())) {
                    return positionBookDescriptor;
                }
                return descriptor;
            }
        }) {
            return (BaseTradingRecord) input.readObject();
        }
    }

    // Mirrors the serialized fields of BaseTradingRecord.
    private static final class SerializedRecordState implements Serializable {
        @Serial
        private static final long serialVersionUID = 7960596064337713648L;

        private final TradeType startingType;
        private final ExecutionMatchPolicy matchPolicy;
        private final Object positionBook;
        private final Integer startIndex;
        private final Integer endIndex;
        private final String name;
        private final int nextTradeIndex;
        private final long modificationCount;
        private final Num totalFees;
        private final long nextSequence;

        private SerializedRecordState(TradeType startingType, ExecutionMatchPolicy matchPolicy, Object positionBook,
                int nextTradeIndex, long nextSequence) {
            this.startingType = startingType;
            this.matchPolicy = matchPolicy;
            this.positionBook = positionBook;
            this.startIndex = null;
            this.endIndex = null;
            this.name = "TestRecord";
            this.nextTradeIndex = nextTradeIndex;
            this.modificationCount = 0L;
            this.totalFees = null;
            this.nextSequence = nextSequence;
        }
    }

    // Mirrors the serialized fields of BaseTradingRecord.PositionBook.
    private static final class SerializedPositionBookState implements Serializable {
        @Serial
        private static final long serialVersionUID = -6897162194206253952L;

        private final TradeType startingType;
        private final ExecutionMatchPolicy matchPolicy;
        private final Object openLots;
        private final Object closedPositions;

        private SerializedPositionBookState(TradeType startingType, ExecutionMatchPolicy matchPolicy, Object openLots,
                Object closedPositions) {
            this.startingType = startingType;
            this.matchPolicy = matchPolicy;
            this.openLots = openLots;
            this.closedPositions = closedPositions;
        }
    }

    private static void assertDecimal(long expected, Num actual, String message) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual.bigDecimalValue()), message + ": " + actual);
    }
}
