/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.Objects;
import java.util.function.ToIntFunction;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.analysis.cost.LinearBorrowingCostModel.Applicability;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.ConstantIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Borrowing costs on the current market value, accrued at the venue's own
 * times. Each accrual costs {@code rate * mark * heldAmount}, where the rate is
 * per accrual: for a yearly rate accrued daily on a 360-day basis, supply
 * {@code yearlyRate / 360}.
 *
 * <p>
 * The {@link AccrualSchedule} decides how many accruals fall between two bar
 * ends, so nights, weekends and holidays without bars are charged as the venue
 * charges them:
 *
 * <pre>{@code
 * // 24/7 venue, hourly
 * new BorrowingCostModel(series, 0.00001, AccrualSchedule.every(Duration.ofHours(1)), Applicability.SHORT_ONLY);
 * // stock loan, every calendar day at midnight in New York
 * new BorrowingCostModel(series, 0.03 / 360, AccrualSchedule.daily(LocalTime.MIDNIGHT, newYork),
 *         Applicability.SHORT_ONLY);
 * }</pre>
 *
 * <p>
 * An accrual uses the rate and mark of the last bar that ended at or before it,
 * never a later one. A weekend therefore accrues on Friday's values. Fills
 * count as made at their bar's end: accruals start after the entry bar and
 * include the exit bar. Fees a venue charges for opening a loan belong in the
 * transaction cost model.
 *
 * <p>
 * The cost is {@code NaN} when it cannot be determined: a rate or mark needed
 * for an accrual is missing, the series does not hold the entry bar, or a
 * position closed after the last bar. An open position accrues through the last
 * bar.
 *
 * @see LinearBorrowingCostModel
 * @see FundingCostModel
 * @since 0.31.2
 */
public final class BorrowingCostModel implements CostModel {

    private final Indicator<Num> rate;
    private final Indicator<Num> mark;
    private final AccrualSchedule schedule;
    private final Applicability applicability;
    private final FundingCostModel accruals;

    /**
     * Charges a fixed rate on close prices.
     *
     * @param series         the traded series
     * @param ratePerAccrual finite rate per accrual; negative for a rebate
     * @param schedule       when the venue accrues
     * @param applicability  which position sides borrow
     * @throws NullPointerException     if any argument is null
     * @throws IllegalArgumentException if the rate is not finite or not
     *                                  representable by the series' numeric type
     * @since 0.31.2
     */
    public BorrowingCostModel(BarSeries series, Number ratePerAccrual, AccrualSchedule schedule,
            Applicability applicability) {
        this(fixedRate(series, ratePerAccrual), new ClosePriceIndicator(series), schedule, applicability);
    }

    /**
     * Charges historical rates on historical marks.
     *
     * @param ratePerAccrual the rate per accrual known at each bar's end
     * @param mark           the price the venue values the loan at, known at each
     *                       bar's end
     * @param schedule       when the venue accrues
     * @param applicability  which position sides borrow
     * @throws NullPointerException     if any argument or an indicator's series is
     *                                  null
     * @throws IllegalArgumentException if the indicators use different series
     * @since 0.31.2
     */
    public BorrowingCostModel(Indicator<Num> ratePerAccrual, Indicator<Num> mark, AccrualSchedule schedule,
            Applicability applicability) {
        this.rate = Objects.requireNonNull(ratePerAccrual, "ratePerAccrual");
        this.mark = Objects.requireNonNull(mark, "mark");
        this.schedule = Objects.requireNonNull(schedule, "schedule");
        this.applicability = Objects.requireNonNull(applicability, "applicability");
        BarSeries series = IndicatorUtils.requireSameSeries(ratePerAccrual, mark);
        this.accruals = new FundingCostModel(new ConstantIndicator<>(series, series.numFactory().one()),
                new AccruedChargeIndicator(ratePerAccrual, mark, schedule));
    }

    private static Indicator<Num> fixedRate(BarSeries series, Number ratePerAccrual) {
        Objects.requireNonNull(series, "series");
        Objects.requireNonNull(ratePerAccrual, "ratePerAccrual");
        try {
            BigDecimal value = new BigDecimal(ratePerAccrual.toString());
            Num rate = series.numFactory().numOf(value);
            if (!Num.isFinite(rate) || rate.isZero() && value.signum() != 0) {
                throw new IllegalArgumentException("Rate is not representable by the series' numeric type");
            }
            return new ConstantIndicator<>(series, rate);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Rate must be finite", exception);
        }
    }

    /**
     * Returns zero: a price and amount alone contain no holding window.
     *
     * @since 0.31.2
     */
    @Override
    public Num calculate(Num price, Num amount) {
        return accruals.calculate(price, amount);
    }

    /**
     * Calculates the complete borrowing cost of a closed position.
     *
     * @throws NullPointerException            if the position is null
     * @throws IllegalArgumentException        if the position is open
     * @throws ConcurrentModificationException if the series kept changing during
     *                                         the calculation
     * @since 0.31.2
     */
    @Override
    public Num calculate(Position position) {
        Objects.requireNonNull(position, "position");
        if (position.isOpened()) {
            throw new IllegalArgumentException(
                    "Position is not closed. Final index of observation needs to be provided.");
        }
        return calculate(position, position.isClosed() ? FundingCostModel.lastFillIndex(position.getExit()) : -1);
    }

    /**
     * Calculates the borrowing cost accrued through the supplied index.
     *
     * @throws NullPointerException            if the position is null
     * @throws ConcurrentModificationException if the series kept changing during
     *                                         the calculation
     * @since 0.31.2
     */
    @Override
    public Num calculate(Position position, int finalIndex) {
        Objects.requireNonNull(position, "position");
        if (!borrows(position) || finalIndex <= position.getEntry().getIndex()) {
            return mark.getBarSeries().numFactory().zero();
        }
        return calculate(position, finalIndex, finalIndex)[0];
    }

    /**
     * Single-pass override of {@link CostModel#calculate(Position, int, int)}.
     *
     * @throws NullPointerException            if the position is null
     * @throws IllegalArgumentException        if the range is negative, reversed or
     *                                         too long
     * @throws ConcurrentModificationException if the series kept changing during
     *                                         the calculation
     * @since 0.31.2
     */
    @Override
    public Num[] calculate(Position position, int firstIndex, int finalIndex) {
        Objects.requireNonNull(position, "position");
        if (!borrows(position)) {
            Num[] costs = FundingCostModel.costsForRange(firstIndex, finalIndex);
            Arrays.fill(costs, mark.getBarSeries().numFactory().zero());
            return costs;
        }
        return FundingCostModel.retrying(() -> evaluate(position, firstIndex, finalIndex));
    }

    private Num[] evaluate(Position position, int firstIndex, int finalIndex) {
        BarSeries series = mark.getBarSeries();
        int exitIndex = position.isClosed() ? FundingCostModel.lastFillIndex(position.getExit()) : -1;
        int requiredEnd = Math.min(finalIndex, exitIndex);
        int entryIndex = position.getEntry().getIndex();
        FundingCostModel.InputWindow window;
        boolean entryRetained;
        Num[] costs;
        do {
            window = FundingCostModel.InputWindow.capture(series);
            entryRetained = window.beginIndex() <= entryIndex && entryIndex <= window.endIndex();
            if (entryRetained) {
                try {
                    costs = accruals.calculate(position, firstIndex, finalIndex);
                } catch (IndexOutOfBoundsException e) {
                    window.validate(series);
                    throw e;
                }
            } else {
                costs = FundingCostModel.costsForRange(firstIndex, finalIndex);
                Arrays.fill(costs, series.numFactory().zero());
            }
            window.validate(series);
            // The exit bar was appended meanwhile, so it is priced after all.
        } while (window.endIndex() < requiredEnd && requiredEnd <= series.getEndIndex());

        for (int offset = 0; offset < costs.length; offset++) {
            int index = firstIndex + offset;
            if (index > entryIndex && (!entryRetained || Math.min(index, exitIndex) > window.endIndex())) {
                costs[offset] = NaN.NaN;
            } else if (position.getEntry().isSell() && !costs[offset].isZero()) {
                costs[offset] = costs[offset].negate();
            }
        }
        return costs;
    }

    private boolean borrows(Position position) {
        Trade entry = position.getEntry();
        return entry != null && switch (applicability) {
        case BOTH -> true;
        case LONG_ONLY -> entry.isBuy();
        case SHORT_ONLY -> entry.isSell();
        };
    }

    /**
     * Compares the indicator and schedule instances, not their current values.
     *
     * @since 0.31.2
     */
    @Override
    public boolean equals(CostModel otherModel) {
        return otherModel instanceof BorrowingCostModel other && rate == other.rate && mark == other.mark
                && schedule == other.schedule && applicability == other.applicability;
    }

    /**
     * When a venue accrues borrowing costs. Implement it for conventions the
     * factories do not cover.
     *
     * @since 0.31.2
     */
    @FunctionalInterface
    public interface AccrualSchedule {

        /**
         * Counts the accruals in {@code (after, through]}. Splitting a range must not
         * change its total.
         *
         * @param after   the start, exclusive
         * @param through the end, inclusive
         * @return the number of accruals, not negative
         * @since 0.31.2
         */
        long accrualsBetween(Instant after, Instant through);

        /**
         * Accrues around the clock at UTC-aligned multiples of the interval, such as
         * every full hour.
         *
         * @param interval positive whole seconds
         * @return the schedule
         * @throws NullPointerException     if the interval is null
         * @throws IllegalArgumentException if the interval is not positive or has a
         *                                  fraction of a second
         * @since 0.31.2
         */
        static AccrualSchedule every(Duration interval) {
            Objects.requireNonNull(interval, "interval");
            long seconds = interval.getSeconds();
            if (seconds <= 0 || interval.getNano() != 0) {
                throw new IllegalArgumentException("Interval must be positive whole seconds");
            }
            return (after, through) -> Math.floorDiv(through.getEpochSecond(), seconds)
                    - Math.floorDiv(after.getEpochSecond(), seconds);
        }

        /**
         * Accrues once every calendar day, weekends and holidays included.
         *
         * @param time the local time of the accrual
         * @param zone the venue's time zone
         * @return the schedule
         * @throws NullPointerException if any argument is null
         * @since 0.31.2
         */
        static AccrualSchedule daily(LocalTime time, ZoneId zone) {
            return daily(time, zone, date -> 1);
        }

        /**
         * Accrues daily with a number of accruals per date, for venues with a trading
         * calendar: zero on days without a charge, or several on a day that also covers
         * a weekend or holiday.
         *
         * @param time            the local time of the accrual
         * @param zone            the venue's time zone
         * @param accrualsPerDate the number of accruals on the local date, not negative
         * @return the schedule
         * @throws NullPointerException if any argument is null
         * @since 0.31.2
         */
        static AccrualSchedule daily(LocalTime time, ZoneId zone, ToIntFunction<LocalDate> accrualsPerDate) {
            Objects.requireNonNull(time, "time");
            Objects.requireNonNull(zone, "zone");
            Objects.requireNonNull(accrualsPerDate, "accrualsPerDate");
            return (after, through) -> {
                long count = 0;
                LocalDate last = through.atZone(zone).toLocalDate();
                // A daylight-saving gap can push an accrual into the next local date.
                for (LocalDate date = after.atZone(zone).toLocalDate().minusDays(1); !date.isAfter(last); date = date
                        .plusDays(1)) {
                    Instant accrual = date.atTime(time).atZone(zone).toInstant();
                    if (accrual.isAfter(after) && !accrual.isAfter(through)) {
                        count += accrualsPerDate.applyAsInt(date);
                    }
                }
                return count;
            };
        }
    }

    private static final class AccruedChargeIndicator extends AbstractIndicator<Num> {

        private final Indicator<Num> rate;
        private final Indicator<Num> mark;
        private final AccrualSchedule schedule;

        private AccruedChargeIndicator(Indicator<Num> rate, Indicator<Num> mark, AccrualSchedule schedule) {
            super(mark.getBarSeries());
            this.rate = rate;
            this.mark = mark;
            this.schedule = schedule;
        }

        @Override
        public Num getValue(int index) {
            BarSeries series = getBarSeries();
            Instant previousEnd = series.getBar(index - 1).getEndTime();
            Instant end = series.getBar(index).getEndTime();
            try {
                long total = schedule.accrualsBetween(previousEnd, end);
                long beforeEnd = schedule.accrualsBetween(previousEnd, end.minusNanos(1));
                if (beforeEnd < 0 || total < beforeEnd) {
                    return NaN.NaN;
                }
                return charge(index - 1, beforeEnd).plus(charge(index, total - beforeEnd));
            } catch (ArithmeticException | DateTimeException e) {
                // unrepresentable result, or a bar time outside the calendar's range
                return NaN.NaN;
            }
        }

        private Num charge(int index, long count) {
            Num accrualCount = getBarSeries().numFactory().numOf(count);
            if (count == 0) {
                return accrualCount;
            }
            Num rateValue = rate.getValue(index);
            Num markValue = mark.getValue(index);
            Num charge = rateValue.multipliedBy(markValue);
            boolean underflow = charge.isZero() && !rateValue.isZero() && !markValue.isZero();
            return underflow ? NaN.NaN : charge.multipliedBy(accrualCount);
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }
}
