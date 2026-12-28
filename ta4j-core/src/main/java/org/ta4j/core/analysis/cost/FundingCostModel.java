/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.TradeFill;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Funding settlements at historical mark prices. Each bar in
 * {@code (entryIndex, min(lastExitIndex, finalIndex)]} costs
 * {@code rate * mark * heldAmount}, negated for shorts; positive costs are
 * paid. A NaN rate means no settlement. Assumes close fills, so pair it with
 * {@link org.ta4j.core.backtest.TradeOnCurrentCloseModel}: a bar settles the
 * quantity held before that bar's entry and exit fills, so funding continues
 * through the last fill of an aggregate exit.
 *
 * @since 0.30.2
 */
public final class FundingCostModel implements CostModel {

    private static final int READ_ATTEMPTS = 3;

    private final Indicator<Num> fundingRate;
    private final Indicator<Num> markPrice;

    /**
     * Uses the funding series' close price as the mark price.
     *
     * @param fundingRate settlement rates, not annualized rates
     * @throws NullPointerException if the indicator or its series is null
     * @since 0.30.2
     */
    public FundingCostModel(Indicator<Num> fundingRate) {
        this(fundingRate, new ClosePriceIndicator(Objects.requireNonNull(fundingRate, "fundingRate").getBarSeries()));
    }

    /**
     * Uses explicit historical settlement rates and mark prices.
     *
     * @param fundingRate settlement rates; NaN denotes no settlement
     * @param markPrice   mark prices at the same absolute indices
     * @throws NullPointerException     if either indicator or its series is null
     * @throws IllegalArgumentException if the series use incompatible numeric types
     * @since 0.30.2
     */
    public FundingCostModel(Indicator<Num> fundingRate, Indicator<Num> markPrice) {
        this.fundingRate = Objects.requireNonNull(fundingRate, "fundingRate");
        this.markPrice = Objects.requireNonNull(markPrice, "markPrice");
        Objects.requireNonNull(fundingRate.getBarSeries(), "fundingRate series");
        Objects.requireNonNull(markPrice.getBarSeries(), "markPrice series");
        if (!fundingRate.getBarSeries().numFactory().produces(markPrice.getBarSeries().numFactory().one())) {
            throw new IllegalArgumentException("Funding rates and mark prices must use compatible numeric types");
        }
    }

    /**
     * Creates fixed-rate funding settled on UTC epoch-aligned interval boundaries,
     * using close prices as marks.
     *
     * @param series          the price and scheduling series
     * @param ratePerInterval finite rate per settlement, possibly negative
     * @param interval        positive settlement interval
     * @return the holding cost model
     * @throws NullPointerException     if any argument is null
     * @throws IllegalArgumentException if the rate is non-finite or the interval is
     *                                  not positive
     * @since 0.30.2
     */
    public static FundingCostModel fixedRate(BarSeries series, Number ratePerInterval, Duration interval) {
        Objects.requireNonNull(series, "series");
        Objects.requireNonNull(ratePerInterval, "ratePerInterval");
        Objects.requireNonNull(interval, "interval");
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("Interval must be positive");
        }
        BigDecimal rate;
        try {
            rate = new BigDecimal(ratePerInterval.toString());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Rate must be finite", exception);
        }
        return new FundingCostModel(new ScheduledRateIndicator(series, rate, interval));
    }

    /**
     * Returns zero: a price and amount alone contain no holding window.
     *
     * @since 0.30.2
     */
    @Override
    public Num calculate(Num price, Num amount) {
        Objects.requireNonNull(amount, "amount");
        return Objects.requireNonNull(price, "price").getNumFactory().zero();
    }

    /**
     * Calculates the complete funding cost of a closed position.
     *
     * @throws IllegalArgumentException        if the position is open
     * @throws NullPointerException            if the position is null
     * @throws ConcurrentModificationException if a consistent input read cannot be
     *                                         obtained after bounded retries
     * @since 0.30.2
     */
    @Override
    public Num calculate(Position position) {
        Objects.requireNonNull(position, "position");
        if (position.isOpened()) {
            throw new IllegalArgumentException(
                    "Position is not closed. Final index of observation needs to be provided.");
        }
        return calculate(position, position.isClosed() ? lastFillIndex(position.getExit()) : -1);
    }

    /**
     * Calculates funding through the supplied index, capped at the last exit fill.
     *
     * @throws NullPointerException            if the position is null
     * @throws ConcurrentModificationException if a consistent input read cannot be
     *                                         obtained after bounded retries
     * @since 0.30.2
     */
    @Override
    public Num calculate(Position position, int finalIndex) {
        Objects.requireNonNull(position, "position");
        return retrying(() -> evaluate(position, finalIndex));
    }

    private Num evaluate(Position position, int finalIndex) {
        BarSeries rates = fundingRate.getBarSeries();
        BarSeries marks = markPrice.getBarSeries();
        Num total = rates.numFactory().zero();
        Trade entry = position.getEntry();
        if (entry == null) {
            return total;
        }
        InputWindow rateWindow = InputWindow.capture(rates);
        InputWindow markWindow = marks == rates ? rateWindow : InputWindow.capture(marks);
        long start = Math.max((long) entry.getIndex() + 1, Math.max(rateWindow.beginIndex(), markWindow.beginIndex()));
        int end = Math.min(finalIndex, Math.min(rateWindow.endIndex(), markWindow.endIndex()));
        Trade exit = position.isClosed() ? position.getExit() : null;
        if (exit != null) {
            end = Math.min(end, lastFillIndex(exit));
        }
        for (long index = start; index <= end; index++) {
            Num settlement = settlement(entry, exit, (int) index, rateWindow, markWindow);
            if (settlement != null) {
                total = accumulate(total, settlement);
            }
        }
        if (start <= end) {
            validateHistory(rateWindow, markWindow);
        }
        return total;
    }

    /**
     * Single-pass override of {@link CostModel#calculate(Position, int, int)}.
     *
     * @throws ConcurrentModificationException if a consistent input read cannot be
     *                                         obtained after bounded retries
     * @since 0.30.2
     */
    @Override
    public Num[] calculate(Position position, int firstIndex, int finalIndex) {
        Objects.requireNonNull(position, "position");
        return retrying(() -> evaluate(position, firstIndex, finalIndex));
    }

    private Num[] evaluate(Position position, int firstIndex, int finalIndex) {
        Num[] costs = costsForRange(firstIndex, finalIndex);
        Trade entry = position.getEntry();
        if (entry == null) {
            Arrays.fill(costs, calculate(position, firstIndex));
            return costs;
        }
        Num zero = entry.getAmount().getNumFactory().zero();
        if (finalIndex < entry.getIndex()) {
            Arrays.fill(costs, zero);
            return costs;
        }

        BarSeries rates = fundingRate.getBarSeries();
        BarSeries marks = markPrice.getBarSeries();
        InputWindow rateWindow = InputWindow.capture(rates);
        InputWindow markWindow = marks == rates ? rateWindow : InputWindow.capture(marks);
        long start = Math.max((long) entry.getIndex() + 1, Math.max(rateWindow.beginIndex(), markWindow.beginIndex()));
        int end = Math.min(finalIndex, Math.min(rateWindow.endIndex(), markWindow.endIndex()));
        Trade exit = position.isClosed() ? position.getExit() : null;
        if (exit != null) {
            end = Math.min(end, lastFillIndex(exit));
        }

        Num total = rates.numFactory().zero();
        for (long index = start; index < firstIndex && index <= end; index++) {
            Num settlement = settlement(entry, exit, (int) index, rateWindow, markWindow);
            if (settlement != null) {
                total = accumulate(total, settlement);
            }
        }
        Num cost = total;
        for (int offset = 0; offset < costs.length; offset++) {
            int index = firstIndex + offset;
            if (index >= start && index <= end) {
                Num settlement = settlement(entry, exit, index, rateWindow, markWindow);
                if (settlement != null) {
                    total = accumulate(total, settlement);
                    cost = total;
                }
            }
            costs[offset] = index < entry.getIndex() ? zero : cost;
        }
        if (start <= end) {
            validateHistory(rateWindow, markWindow);
        }
        return costs;
    }

    static Num[] costsForRange(int firstIndex, int finalIndex) {
        long length = (long) finalIndex - firstIndex + 1;
        if (firstIndex < 0 || finalIndex < firstIndex || length > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid index range");
        }
        return new Num[(int) length];
    }

    private static Num accumulate(Num total, Num settlement) {
        try {
            // two finite settlements can still overflow the running total
            Num sum = total.plus(settlement);
            return Num.isFinite(sum) ? sum : NaN.NaN;
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    private void validateHistory(InputWindow rateWindow, InputWindow markWindow) {
        BarSeries rates = fundingRate.getBarSeries();
        BarSeries marks = markPrice.getBarSeries();
        rateWindow.validate(rates);
        if (marks != rates) {
            markWindow.validate(marks);
        }
    }

    private Num settlement(Trade entry, Trade exit, int index, InputWindow rateWindow, InputWindow markWindow) {
        try {
            return settlement(entry, exit, index);
        } catch (IndexOutOfBoundsException e) {
            // bars removed mid-calculation call for a retry, not this exception
            validateHistory(rateWindow, markWindow);
            throw e;
        }
    }

    private Num settlement(Trade entry, Trade exit, int index) {
        Num rate = stableRead(fundingRate, index);
        if (!Num.isValid(rate) || rate.isZero()) {
            return null;
        }
        try {
            Num held = heldAmount(entry, exit, index);
            if (held.isZero()) {
                return null;
            }
            Num mark = stableRead(markPrice, index);
            Num cost = rate.multipliedBy(mark).multipliedBy(held);
            boolean underflow = cost.isZero() && !mark.isZero();
            if (!Num.isFinite(rate) || !Num.isFinite(mark) || !Num.isFinite(cost) || underflow) {
                return NaN.NaN;
            }
            return entry.isBuy() ? cost : cost.negate();
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    private static Num stableRead(Indicator<Num> indicator, int index) {
        Num value = TransientAwareRead.read(indicator, index);
        for (int attempt = 1; attempt < READ_ATTEMPTS && !Num.isValid(value); attempt++) {
            value = TransientAwareRead.read(indicator, index);
        }
        return value;
    }

    // Access the existing protected transient-read mechanism without adding a
    // public API or introducing another cache around the funding inputs.
    private abstract static class TransientAwareRead extends CachedIndicator<Num> {

        private TransientAwareRead(BarSeries series) {
            super(series);
        }

        private static Num read(Indicator<Num> indicator, int index) {
            try {
                return readNonTransient(indicator::getValue, index);
            } catch (TransientValueException e) {
                throw new ConcurrentModificationException("Transient holding cost input at index " + index, e);
            }
        }
    }

    private static Num heldAmount(Trade entry, Trade exit, int index) {
        Num zero = entry.getAmount().getNumFactory().zero();
        Num held = zero;
        List<TradeFill> fills = entry.getRecordedFills();
        if (fills == null) {
            held = entry.getAmount();
        } else {
            for (TradeFill fill : fills) {
                if (fill.index() < index) {
                    held = held.plus(fill.amount());
                }
            }
        }
        List<TradeFill> exitFills = exit == null ? null : exit.getRecordedFills();
        boolean exited = false;
        if (exitFills != null) {
            for (TradeFill fill : exitFills) {
                if (fill.index() < index) {
                    held = held.minus(fill.amount());
                    exited = true;
                }
            }
        }
        // Exit fills beyond the quantity entered so far never reverse the side.
        return exited && held.isNegative() ? zero : held;
    }

    // An aggregate exit's index is its first fill; funding continues until its
    // last fill closes the remaining quantity.
    static int lastFillIndex(Trade exit) {
        int last = exit.getIndex();
        List<TradeFill> fills = exit.getRecordedFills();
        if (fills != null) {
            for (TradeFill fill : fills) {
                last = Math.max(last, fill.index());
            }
        }
        return last;
    }

    private static <T> T retrying(Supplier<T> calculation) {
        for (int attempt = 1;; attempt++) {
            try {
                return calculation.get();
            } catch (ConcurrentModificationException e) {
                if (attempt >= READ_ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    /**
     * Compares the indicator instances, not their current values.
     *
     * @since 0.30.2
     */
    @Override
    public boolean equals(CostModel otherModel) {
        return otherModel instanceof FundingCostModel other && fundingRate == other.fundingRate
                && markPrice == other.markPrice;
    }

    private record InputWindow(int beginIndex, int endIndex, long revision) {

        private static InputWindow capture(BarSeries series) {
            return series.withReadLock(() -> new InputWindow(series.getBeginIndex(), series.getEndIndex(),
                    series.getBarHistoryRevision()));
        }

        private void validate(BarSeries series) {
            series.withReadLock(() -> {
                if (series.getBeginIndex() != beginIndex || series.getEndIndex() < endIndex
                        || series.getBarHistoryRevision() != revision) {
                    throw new ConcurrentModificationException("Holding cost input history changed during evaluation");
                }
            });
        }
    }

    private static final class ScheduledRateIndicator extends AbstractIndicator<Num> {
        private static final BigInteger NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000);
        private final Num rate;
        private final Duration interval;
        private final BigInteger intervalNanos;

        private ScheduledRateIndicator(BarSeries series, BigDecimal rate, Duration interval) {
            super(series);
            this.rate = series.numFactory().numOf(rate);
            this.interval = interval;
            this.intervalNanos = BigInteger.valueOf(interval.getSeconds())
                    .multiply(NANOS_PER_SECOND)
                    .add(BigInteger.valueOf(interval.getNano()));
        }

        @Override
        public Num getValue(int index) {
            BarSeries series = getBarSeries();
            Bar bar = series.getBar(index);
            Instant start = index > series.getBeginIndex() ? series.getBar(index - 1).getEndTime() : bar.getBeginTime();
            Instant end = bar.getEndTime();
            if (interval.getNano() == 0) {
                long count = Math.floorDiv(end.getEpochSecond(), interval.getSeconds())
                        - Math.floorDiv(start.getEpochSecond(), interval.getSeconds());
                return rate.multipliedBy(series.numFactory().numOf(count));
            }
            BigInteger count = settlementNumber(end).subtract(settlementNumber(start));
            return rate.multipliedBy(series.numFactory().numOf(count));
        }

        private BigInteger settlementNumber(Instant instant) {
            BigInteger nanos = BigInteger.valueOf(instant.getEpochSecond())
                    .multiply(NANOS_PER_SECOND)
                    .add(BigInteger.valueOf(instant.getNano()));
            BigInteger[] division = nanos.divideAndRemainder(intervalNanos);
            return nanos.signum() < 0 && division[1].signum() != 0 ? division[0].subtract(BigInteger.ONE) : division[0];
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }
}
