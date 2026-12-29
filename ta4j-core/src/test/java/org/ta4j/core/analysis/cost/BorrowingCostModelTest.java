/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.BaseStrategy;
import org.ta4j.core.Indicator;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.TradeFill;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.analysis.CashFlow;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.cost.BorrowingCostModel.AccrualSchedule;
import org.ta4j.core.analysis.cost.LinearBorrowingCostModel.Applicability;
import org.ta4j.core.backtest.BarSeriesManager;
import org.ta4j.core.backtest.TradeOnCurrentCloseModel;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedNumIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import org.ta4j.core.rules.FixedRule;

class BorrowingCostModelTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final AccrualSchedule HOURLY = AccrualSchedule.every(Duration.ofHours(1));

    static Stream<NumFactory> factories() {
        return Stream.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance());
    }

    @ParameterizedTest
    @MethodSource("factories")
    void calendarDayAccrualChargesWeekendAtFridayMark(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.36 / 360,
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);
        Position position = shortPosition(factory, model, 0, 3);

        // 10 held: Thu night at 100, Fri to Sun nights at 110, Mon night at 120
        assertNumEquals(1.0 + 3 * 1.1 + 1.2, model.calculate(position));
        assertCosts(model.calculate(position, 0, 4), 0, 1.0, 4.3, 5.5, 5.5);
        assertNumEquals(4.3, model.calculate(new Position(position.getEntry(), new ZeroCostModel(), model), 2));
    }

    @ParameterizedTest
    @MethodSource("factories")
    void venueCalendarDecidesWhichDatesAccrue(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        Set<LocalDate> holidays = Set.of(LocalDate.of(2026, 1, 12));
        AccrualSchedule tradingDays = AccrualSchedule.daily(LocalTime.of(17, 0), NEW_YORK,
                date -> date.getDayOfWeek().getValue() >= DayOfWeek.SATURDAY.getValue() || holidays.contains(date) ? 0
                        : 1);
        AccrualSchedule tripleFriday = AccrualSchedule.daily(LocalTime.of(17, 0), NEW_YORK,
                date -> switch (date.getDayOfWeek()) {
                case FRIDAY -> 3;
                case SATURDAY, SUNDAY -> 0;
                default -> 1;
                });

        assertCosts(accrued(series, 0.001, tradingDays), 0, 1.0, 2.1, 2.1);
        assertCosts(accrued(series, 0.001, tripleFriday), 0, 1.0, 4.3, 5.5);
    }

    @ParameterizedTest
    @MethodSource("factories")
    void accrualAtBarEndUsesThatCloseAndEarlierOnesThePreviousClose(NumFactory factory) {
        BarSeries series = series(factory);
        addBar(series, "2026-01-10T10:00:00Z", 100);
        addBar(series, "2026-01-10T11:00:00Z", 110);
        addBar(series, "2026-01-10T13:30:00Z", 120);
        addBar(series, "2026-01-10T14:00:00Z", 130);

        assertCosts(accrued(series, 0.001, HOURLY), 0, 1.1, 1.1 + 2 * 1.1, 3.3 + 1.3);
    }

    @ParameterizedTest
    @MethodSource("factories")
    void rateIsReadAsOfTheAccrual(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        Indicator<Num> rates = new FixedNumIndicator(series, 0.001, 0.002, 0.003, Double.NaN);
        BorrowingCostModel model = new BorrowingCostModel(rates, new ClosePriceIndicator(series),
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);

        assertCosts(model.calculate(shortPosition(factory, model, 0, 3), 0, 3), 0, 1.0, 1.0 + 3 * 2.2,
                1.0 + 3 * 2.2 + 3.6);
    }

    @ParameterizedTest
    @MethodSource("factories")
    void missingRateOrMarkMakesTheCostUndefinedOnlyWhenAccrued(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        AccrualSchedule midnight = AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK);
        Indicator<Num> close = new ClosePriceIndicator(series);
        Indicator<Num> gap = new FixedNumIndicator(series, 0.001, Double.NaN, 0.001, 0.001);

        for (BorrowingCostModel model : List.of(new BorrowingCostModel(gap, close, midnight, Applicability.BOTH),
                new BorrowingCostModel(close, gap, midnight, Applicability.BOTH))) {
            Position position = shortPosition(factory, model, 0, 3);
            Num[] costs = model.calculate(position, 0, 3);
            assertFalse(costs[1].isNaN());
            assertTrue(costs[2].isNaN());
            assertTrue(costs[3].isNaN());
            assertTrue(model.calculate(position).isNaN());
            assertFalse(model.calculate(shortPosition(factory, model, 2, 3)).isNaN());
        }
    }

    @ParameterizedTest
    @MethodSource("factories")
    void borrowerPaysOnEitherApplicableSide(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        AccrualSchedule midnight = AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK);
        double[][] expectedLongShort = { { 0, 5.5 }, { 5.5, 0 }, { 5.5, 5.5 } };
        for (Applicability applicability : Applicability.values()) {
            BorrowingCostModel model = new BorrowingCostModel(series, 0.001, midnight, applicability);
            Position longPosition = new Position(Trade.buyAt(0, factory.hundred(), factory.numOf(10)),
                    Trade.sellAt(3, factory.hundred(), factory.numOf(10)), new ZeroCostModel(), model);
            Position shortPosition = shortPosition(factory, model, 0, 3);
            double[] expected = expectedLongShort[applicability.ordinal()];
            assertNumEquals(expected[0], model.calculate(longPosition));
            assertNumEquals(expected[0], model.calculate(longPosition, 2, 3)[1]);
            assertNumEquals(expected[1], model.calculate(shortPosition));
            assertNumEquals(expected[1], model.calculate(shortPosition, 2, 3)[1]);
        }
        BorrowingCostModel rebate = new BorrowingCostModel(series, -0.001, midnight, Applicability.SHORT_ONLY);
        assertNumEquals(-5.5, rebate.calculate(shortPosition(factory, rebate, 0, 3)));
    }

    @ParameterizedTest
    @MethodSource("factories")
    void partialFillsAccrueOnTheQuantityStillBorrowed(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001,
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);
        Trade entry = Trade.fromFills(TradeType.SELL, List.of(new TradeFill(0, factory.hundred(), factory.numOf(4)),
                new TradeFill(1, factory.hundred(), factory.numOf(6))));
        Trade exit = Trade.fromFills(TradeType.BUY, List.of(new TradeFill(2, factory.hundred(), factory.numOf(7)),
                new TradeFill(3, factory.hundred(), factory.numOf(3))));
        Position position = new Position(entry, exit, RecordedTradeCostModel.INSTANCE, model);

        assertNumEquals(0.4 + 3 * 1.1 + 0.36, model.calculate(position));
    }

    @ParameterizedTest
    @MethodSource("factories")
    void laterBarsNeverChangeEarlierMarks(NumFactory factory) {
        BarSeries prefix = series(factory);
        addBar(prefix, "2026-01-10T10:00:00Z", 100);
        addBar(prefix, "2026-01-10T11:00:00Z", 100);
        BarSeries full = series(factory);
        addBar(full, "2026-01-10T10:00:00Z", 100);
        addBar(full, "2026-01-10T11:00:00Z", 100);
        addBar(full, "2026-01-10T20:00:00Z", 100);

        Num prefixMark = curve(prefix).getValue(1);
        assertNumEquals(-1, prefixMark);
        assertNumEquals(prefixMark, curve(full).getValue(1));
        assertNumEquals(-10, curve(full).getValue(2));
    }

    private static CumulativePnL curve(BarSeries series) {
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, HOURLY, Applicability.SHORT_ONLY);
        TradingRecord record = new BarSeriesManager(series, new ZeroCostModel(), model, new TradeOnCurrentCloseModel())
                .run(new BaseStrategy(new FixedRule(0), new FixedRule(2)), TradeType.SELL,
                        series.numFactory().numOf(10));
        return new CumulativePnL(series, record);
    }

    @ParameterizedTest
    @MethodSource("factories")
    void flowsThroughManagerProfitAndCurves(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001,
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);
        TradingRecord record = new BarSeriesManager(series, new ZeroCostModel(), model, new TradeOnCurrentCloseModel())
                .run(new BaseStrategy(new FixedRule(0), new FixedRule(3)), TradeType.SELL, factory.numOf(10));

        assertNumEquals(-300 - 5.5, record.getPositions().getFirst().getProfit());
        CumulativePnL pnl = new CumulativePnL(series, record);
        assertNumEquals(-100 - 1.0, pnl.getValue(1));
        assertNumEquals(-200 - 4.3, pnl.getValue(2));
        assertNumEquals(-300 - 5.5, pnl.getValue(3));
        assertNumEquals(1 - 0.3055, new CashFlow(series, record).getValue(3));
    }

    @ParameterizedTest
    @MethodSource("factories")
    void unavailableHistoryIsUndefinedInsteadOfUndercharged(NumFactory factory) {
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001,
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);
        Position closedAfterEnd = shortPosition(factory, model, 0, 9);
        assertTrue(model.calculate(closedAfterEnd).isNaN());
        assertNumEquals(5.5, model.calculate(closedAfterEnd, 3));
        assertNumEquals(5.5, model.calculate(new Position(closedAfterEnd.getEntry(), new ZeroCostModel(), model), 9));

        series.setMaximumBarCount(3);
        Position evicted = shortPosition(factory, model, 0, 3);
        assertTrue(model.calculate(evicted).isNaN());
        Num[] costs = model.calculate(evicted, 0, 1);
        assertNumEquals(0, costs[0]);
        assertTrue(costs[1].isNaN());
        assertNumEquals(4.5, model.calculate(shortPosition(factory, model, 1, 3)));
    }

    @Test
    void emptyPositionsCostNothingAndOpenOnesNeedAnIndex() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, HOURLY, Applicability.SHORT_ONLY);
        assertNumEquals(0, model.calculate(new Position(TradeType.SELL)));
        assertCosts(model.calculate(new Position(TradeType.SELL), 0, 1), 0, 0);
        assertNumEquals(0, model.calculate(factory.hundred(), factory.two()));
        Position open = new Position(Trade.sellAt(0, factory.hundred(), factory.two()), new ZeroCostModel(), model);
        assertThrows(IllegalArgumentException.class, () -> model.calculate(open));
        assertThrows(IllegalArgumentException.class, () -> model.calculate(open, 2, 1));
    }

    @Test
    void sideThatDoesNotBorrowNeverReadsTheAccrualInputs() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, (after, through) -> {
            throw new IllegalStateException("schedule read");
        }, Applicability.LONG_ONLY);
        Position position = shortPosition(factory, model, 0, 3);

        assertNumEquals(0, model.calculate(position));
        assertCosts(model.calculate(position, 0, 4), 0, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> model.calculate(position, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> model.calculate(position, -1, 1));
    }

    @Test
    void exitBarAppendedDuringTheCalculationIsPriced() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = series(factory);
        addBar(series, "2026-01-10T10:00:00Z", 100);
        addBar(series, "2026-01-10T11:00:00Z", 100);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, (after, through) -> {
            if (series.getEndIndex() == 1) {
                addBar(series, "2026-01-10T12:00:00Z", 100);
            }
            return HOURLY.accrualsBetween(after, through);
        }, Applicability.SHORT_ONLY);

        assertNumEquals(2, model.calculate(shortPosition(factory, model, 0, 2)));
    }

    @Test
    void clearedSeriesIsUndefined() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, HOURLY, Applicability.SHORT_ONLY);
        Position open = new Position(Trade.sellAt(0, factory.hundred(), factory.two()), new ZeroCostModel(), model);
        series.clear();

        assertNumEquals(0, model.calculate(open, 0));
        assertTrue(model.calculate(open, 1).isNaN());
    }

    @Test
    void seriesClearedDuringTheCalculationIsUndefined() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = sessionWeek(factory);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, (after, through) -> {
            series.clear();
            return HOURLY.accrualsBetween(after, through);
        }, Applicability.SHORT_ONLY);

        assertTrue(model.calculate(shortPosition(factory, model, 0, 2)).isNaN());
    }

    @Test
    void exitBarRemovedDuringTheCalculationIsUndefined() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = series(factory);
        addBar(series, "2026-01-10T10:00:00Z", 100);
        addBar(series, "2026-01-10T11:00:00Z", 100);
        addBar(series, "2026-01-10T12:00:00Z", 100);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, (after, through) -> {
            if (series.getEndIndex() == 2) {
                series.clear();
                addBar(series, "2026-01-10T10:00:00Z", 100);
                addBar(series, "2026-01-10T11:00:00Z", 100);
            }
            return HOURLY.accrualsBetween(after, through);
        }, Applicability.SHORT_ONLY);

        assertTrue(model.calculate(shortPosition(factory, model, 0, 2)).isNaN());
    }

    @Test
    void exitBarReplacedDuringTheCalculationIsPriced() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = series(factory);
        addBar(series, "2026-01-10T10:00:00Z", 100);
        addBar(series, "2026-01-10T11:00:00Z", 100);
        addBar(series, "2026-01-10T12:00:00Z", 100);
        AtomicInteger calls = new AtomicInteger();
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001, (after, through) -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                series.clear();
                addBar(series, "2026-01-10T10:00:00Z", 100);
                addBar(series, "2026-01-10T11:00:00Z", 100);
            } else if (call == 3) {
                addBar(series, "2026-01-10T12:00:00Z", 100);
            }
            return HOURLY.accrualsBetween(after, through);
        }, Applicability.SHORT_ONLY);
        Position position = shortPosition(factory, model, 0, 2);

        Num scalar = model.calculate(position);
        calls.set(0);
        Num[] range = model.calculate(position, 0, 2);

        assertNumEquals(2, scalar);
        assertCosts(range, 0, 1, 2);
    }

    @Test
    void missingInputsDoNotMatterWhileNothingIsHeld() {
        NumFactory factory = DoubleNumFactory.getInstance();
        BarSeries series = sessionWeek(factory);
        Indicator<Num> rates = new FixedNumIndicator(series, 0.001, Double.NaN, Double.NaN, Double.NaN);
        BorrowingCostModel model = new BorrowingCostModel(rates, new ClosePriceIndicator(series),
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);
        Trade entry = Trade.fromFills(TradeType.SELL, List.of(new TradeFill(0, factory.hundred(), factory.numOf(10))));
        Trade exit = Trade.fromFills(TradeType.BUY, List.of(new TradeFill(1, factory.hundred(), factory.numOf(10)),
                new TradeFill(3, factory.hundred(), factory.one())));

        assertNumEquals(1, model.calculate(new Position(entry, exit, RecordedTradeCostModel.INSTANCE, model)));
    }

    @Test
    void unrepresentableChargesAreUndefined() {
        BarSeries tiny = series(DoubleNumFactory.getInstance());
        addBar(tiny, "2026-01-10T10:00:00Z", 1e-200);
        addBar(tiny, "2026-01-10T11:00:00Z", 1e-200);
        BorrowingCostModel underflow = new BorrowingCostModel(tiny, 1e-200, HOURLY, Applicability.SHORT_ONLY);
        assertTrue(underflow.calculate(shortPosition(tiny.numFactory(), underflow, 0, 1)).isNaN());

        BarSeries unit = series(tiny.numFactory());
        addBar(unit, "2026-01-10T10:00:00Z", 1);
        addBar(unit, "2026-01-10T11:00:00Z", 1);
        BorrowingCostModel tinyAmount = new BorrowingCostModel(unit, 1e-200, HOURLY, Applicability.SHORT_ONLY);
        Trade dust = Trade.sellAt(0, unit.numFactory().one(), unit.numFactory().numOf(1e-200));
        assertTrue(tinyAmount.calculate(new Position(dust, new ZeroCostModel(), tinyAmount), 1).isNaN());

        NumFactory exact = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY));
        BarSeries inexact = series(exact);
        addBar(inexact, "2026-01-10T10:00:00Z", 1.1);
        addBar(inexact, "2026-01-10T11:00:00Z", 1.1);
        BorrowingCostModel model = new BorrowingCostModel(inexact, 0.11, HOURLY, Applicability.SHORT_ONLY);
        Position position = new Position(Trade.sellAt(0, exact.one(), exact.one()), new ZeroCostModel(), model);
        assertTrue(model.calculate(position, 1).isNaN());
    }

    @Test
    void barTimesOutsideTheCalendarAreUndefined() {
        BarSeries series = series(DoubleNumFactory.getInstance());
        addBar(series, "2026-01-10T10:00:00Z", 100);
        addBar(series, Instant.MAX.toString(), 100);
        BorrowingCostModel model = new BorrowingCostModel(series, 0.001,
                AccrualSchedule.daily(LocalTime.MIDNIGHT, NEW_YORK), Applicability.SHORT_ONLY);

        assertTrue(model.calculate(shortPosition(series.numFactory(), model, 0, 1)).isNaN());
    }

    @Test
    void schedulesCountHalfOpenRanges() {
        Instant ten = Instant.parse("2026-01-10T10:00:00Z");
        assertEquals(0, HOURLY.accrualsBetween(ten, ten.plusSeconds(3599)));
        assertEquals(1, HOURLY.accrualsBetween(ten, ten.plusSeconds(3600)));
        assertEquals(1, HOURLY.accrualsBetween(ten.minusNanos(1), ten));
        assertEquals(1, HOURLY.accrualsBetween(Instant.ofEpochSecond(-1), Instant.EPOCH));

        AccrualSchedule utcTen = AccrualSchedule.daily(LocalTime.of(10, 0), ZoneOffset.UTC);
        assertEquals(0, utcTen.accrualsBetween(ten, ten.plus(Duration.ofDays(1)).minusNanos(1)));
        assertEquals(1, utcTen.accrualsBetween(ten.minusNanos(1), ten));
        assertEquals(7, utcTen.accrualsBetween(ten, ten.plus(Duration.ofDays(7))));
    }

    @Test
    void dailyScheduleAccruesOncePerDateAcrossDaylightSavingChanges() {
        // 02:30 does not exist on 2026-03-08; 01:30 occurs twice on 2026-11-01
        AccrualSchedule spring = AccrualSchedule.daily(LocalTime.of(2, 30), NEW_YORK);
        assertEquals(3,
                spring.accrualsBetween(Instant.parse("2026-03-07T05:00:00Z"), Instant.parse("2026-03-10T04:00:00Z")));
        AccrualSchedule autumn = AccrualSchedule.daily(LocalTime.of(1, 30), NEW_YORK);
        assertEquals(3,
                autumn.accrualsBetween(Instant.parse("2026-10-31T04:00:00Z"), Instant.parse("2026-11-03T05:00:00Z")));
    }

    @Test
    void inconsistentScheduleMakesTheCostUndefined() {
        BarSeries series = sessionWeek(DoubleNumFactory.getInstance());
        assertTrue(accrued(series, 0.001, (after, through) -> -1)[1].isNaN());
    }

    @Test
    void validatesInputsAndComparesInstances() {
        BarSeries series = sessionWeek(DoubleNumFactory.getInstance());
        BarSeries other = sessionWeek(DoubleNumFactory.getInstance());
        Indicator<Num> close = new ClosePriceIndicator(series);
        assertThrows(IllegalArgumentException.class,
                () -> new BorrowingCostModel(series, Double.NaN, HOURLY, Applicability.BOTH));
        assertThrows(IllegalArgumentException.class,
                () -> new BorrowingCostModel(series, new BigDecimal("1E-400"), HOURLY, Applicability.BOTH));
        assertThrows(IllegalArgumentException.class,
                () -> new BorrowingCostModel(new ClosePriceIndicator(other), close, HOURLY, Applicability.BOTH));
        assertThrows(NullPointerException.class, () -> new BorrowingCostModel(series, 0.001, null, Applicability.BOTH));
        assertThrows(NullPointerException.class, () -> new BorrowingCostModel(series, 0.001, HOURLY, null));
        assertThrows(IllegalArgumentException.class, () -> AccrualSchedule.every(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> AccrualSchedule.every(Duration.ofMillis(1500)));

        BorrowingCostModel model = new BorrowingCostModel(close, close, HOURLY, Applicability.BOTH);
        assertTrue(model.equals(new BorrowingCostModel(close, close, HOURLY, Applicability.BOTH)));
        assertFalse(model.equals(new BorrowingCostModel(close, close, HOURLY, Applicability.LONG_ONLY)));
        assertFalse(model.equals(new ZeroCostModel()));
    }

    private static Num[] accrued(BarSeries series, Number rate, AccrualSchedule schedule) {
        BorrowingCostModel model = new BorrowingCostModel(series, rate, schedule, Applicability.SHORT_ONLY);
        return model.calculate(shortPosition(series.numFactory(), model, 0, 3), 0, 3);
    }

    private static Position shortPosition(NumFactory factory, CostModel model, int entry, int exit) {
        return new Position(Trade.sellAt(entry, factory.hundred(), factory.numOf(10)),
                Trade.buyAt(exit, factory.hundred(), factory.numOf(10)), new ZeroCostModel(), model);
    }

    private static void assertCosts(Num[] costs, double... expected) {
        assertEquals(expected.length, costs.length);
        for (int index = 0; index < expected.length; index++) {
            assertNumEquals(expected[index], costs[index]);
        }
    }

    /** Thursday, Friday, Monday and Tuesday sessions ending 16:00 in New York. */
    private static BarSeries sessionWeek(NumFactory factory) {
        BarSeries series = series(factory);
        addBar(series, "2026-01-08T21:00:00Z", 100);
        addBar(series, "2026-01-09T21:00:00Z", 110);
        addBar(series, "2026-01-12T21:00:00Z", 120);
        addBar(series, "2026-01-13T21:00:00Z", 130);
        return series;
    }

    private static BarSeries series(NumFactory factory) {
        return new BaseBarSeriesBuilder().withNumFactory(factory).build();
    }

    private static void addBar(BarSeries series, String end, double close) {
        series.barBuilder()
                .timePeriod(Duration.ofMinutes(30))
                .endTime(Instant.parse(end))
                .openPrice(close)
                .highPrice(close)
                .lowPrice(close)
                .closePrice(close)
                .volume(0)
                .add();
    }
}
