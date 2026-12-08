/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.orderbook;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseOrderBook;
import org.ta4j.core.OrderBook;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.num.NumFactory;

/**
 * L2 history joined to a bar timeline by availability time. Each lookup selects
 * the last observation available at the chosen bar boundary, including the last
 * input observation on a timestamp tie. Event time is not eligibility. Fresh
 * unsynchronized observations remain visible; no lookup skips a gap.
 *
 * <p>
 * The history is either supplied up front (research and backtests) or grown
 * live with {@link #addObservation(OrderBook)} while the bar series grows, for
 * example from an exchange L2 feed maintained with
 * {@link org.ta4j.core.BaseOrderBookBuilder}. Both paths apply the same
 * validation and lookup, so a live run and a replay of its recorded
 * observations select the same books.
 *
 * <p>
 * Like a bar, an observation must be in place before the bar it serves is
 * evaluated: append the book available at a bar's boundary, then evaluate that
 * bar. A lookup always reads the current history, but cached indicators
 * composed on this one keep a value computed before a later append, as they do
 * for any source.
 *
 * <p>
 * Storage is O(retained observations × retained depth); lookup uses O(log
 * observations) comparisons. Append at the cadence lookups need (for example
 * one snapshot per bar boundary), not per exchange update. Nothing is dropped
 * automatically, because a replaced or later bar may move its boundary
 * backwards; a live feed that knows its boundaries only move forward bounds
 * memory with {@link #discardObservationsBefore(Instant)}. Bar boundaries are
 * read on every call. Configuration JSON/expression reconstruction cannot bind
 * this external dataset.
 *
 * @since 0.28.1
 */
public final class OrderBookIndicator extends AbstractIndicator<Optional<OrderBook>> {

    /**
     * Decision boundary. END models a signal at bar close, not an execution fill.
     *
     * @since 0.28.1
     */
    public enum BarTime {
        /**
         * Bar opening boundary.
         * 
         * @since 0.28.1
         */
        BEGIN,
        /**
         * Bar closing boundary.
         * 
         * @since 0.28.1
         */
        END
    }

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final List<OrderBook> observations;
    private final Duration maximumAge;
    private final BarTime barTime;

    /**
     * Starts an empty live history for one market, grown with
     * {@link #addObservation(OrderBook)}.
     *
     * @param series     decision timeline
     * @param maximumAge nonnegative inclusive age limit; zero requires an exact
     *                   match
     * @param barTime    explicit opening or closing decision boundary
     * @throws IllegalArgumentException for negative maximumAge
     * @since 0.30.2
     */
    public OrderBookIndicator(BarSeries series, Duration maximumAge, BarTime barTime) {
        this(series, List.of(), maximumAge, barTime);
    }

    /**
     * Starts from a single market's nondecreasing availability history. Immutable
     * BaseOrderBook instances are reused; external implementations are copied. The
     * caller explicitly binds the market to the series, irrespective of name.
     *
     * @param series       decision timeline
     * @param observations history in arrival order; equal timestamps retain order
     * @param maximumAge   nonnegative inclusive age limit; zero requires an exact
     *                     match
     * @param barTime      explicit opening or closing decision boundary
     * @throws IllegalArgumentException for decreasing availability, mixed market or
     *                                  incompatible numeric values, or negative
     *                                  maximumAge
     * @since 0.28.1
     */
    public OrderBookIndicator(BarSeries series, List<? extends OrderBook> observations, Duration maximumAge,
            BarTime barTime) {
        this(freeze(series, observations, maximumAge, barTime), series, maximumAge, barTime);
    }

    private OrderBookIndicator(List<OrderBook> observations, BarSeries series, Duration maximumAge, BarTime barTime) {
        super(series);
        this.observations = new ArrayList<>(observations);
        this.maximumAge = maximumAge;
        this.barTime = barTime;
    }

    private static List<OrderBook> freeze(BarSeries series, List<? extends OrderBook> observations, Duration maximumAge,
            BarTime barTime) {
        Objects.requireNonNull(series, "series");
        Objects.requireNonNull(observations, "observations");
        Objects.requireNonNull(maximumAge, "maximumAge");
        Objects.requireNonNull(barTime, "barTime");
        if (maximumAge.isNegative()) {
            throw new IllegalArgumentException("maximumAge must be nonnegative");
        }
        List<OrderBook> frozen = new ArrayList<>(observations.size());
        NumFactory numFactory = series.numFactory();
        OrderBook previous = null;
        for (OrderBook observation : observations) {
            BaseOrderBook book = validated(numFactory, previous, observation);
            previous = book;
            frozen.add(book);
        }
        return frozen;
    }

    private static BaseOrderBook validated(NumFactory numFactory, OrderBook previous, OrderBook observation) {
        BaseOrderBook book = BaseOrderBook.copyOf(observation);
        OrderBook.Metadata metadata = book.getMetadata();
        if (previous != null) {
            OrderBook.Metadata last = previous.getMetadata();
            if (metadata.availableTime().isBefore(last.availableTime())) {
                throw new IllegalArgumentException("observations must have nondecreasing availableTime");
            }
            if (!last.venue().equals(metadata.venue()) || !last.instrument().equals(metadata.instrument())
                    || !last.quantityUnit().equals(metadata.quantityUnit())) {
                throw new IllegalArgumentException(
                        "observations must belong to one venue, instrument and quantity unit");
            }
        }
        if (!numFactory.produces(book.numFactory().zero())) {
            throw new IllegalArgumentException("book numeric factory must be compatible with series");
        }
        return book;
    }

    /**
     * Appends the next observation of this indicator's market, typically an
     * immutable snapshot published by a maintained
     * {@link org.ta4j.core.BaseOrderBookBuilder}. The observation is validated
     * exactly as a constructor history entry and becomes visible to the next
     * lookup. Safe to call from a feed thread while other threads read values.
     *
     * @param observation next observation; its availableTime must not precede the
     *                    previous observation's
     * @throws NullPointerException     if observation is null
     * @throws IllegalArgumentException for decreasing availability, a different
     *                                  market or incompatible numeric values; the
     *                                  history is left unchanged
     * @since 0.30.2
     */
    public void addObservation(OrderBook observation) {
        Objects.requireNonNull(observation, "observation");
        // Read before locking: a ConcurrentBarSeries takes its own lock here, and
        // readers may hold it while they wait for this history's lock.
        NumFactory numFactory = getBarSeries().numFactory();
        lock.writeLock().lock();
        try {
            OrderBook previous = observations.isEmpty() ? null : observations.getLast();
            observations.add(validated(numFactory, previous, observation));
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Drops observations that no lookup at {@code boundary} or later can select:
     * every observation before the newest one available at or before it. Lookups at
     * boundaries at or after {@code boundary} are unchanged; earlier ones may
     * become empty. A live feed calls this with the earliest boundary it will still
     * evaluate, for example the first retained bar's closing time when bars only
     * close forward.
     *
     * @param boundary earliest decision boundary later lookups use
     * @return number of observations dropped
     * @throws NullPointerException if boundary is null
     * @since 0.30.2
     */
    public int discardObservationsBefore(Instant boundary) {
        Objects.requireNonNull(boundary, "boundary");
        lock.writeLock().lock();
        try {
            int keepFrom = 0;
            while (keepFrom + 1 < observations.size()
                    && !observations.get(keepFrom + 1).getMetadata().availableTime().isAfter(boundary)) {
                keepFrom++;
            }
            observations.subList(0, keepFrom).clear();
            return keepFrom;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private Instant boundary(Bar bar) {
        return barTime == BarTime.BEGIN ? bar.getBeginTime() : bar.getEndTime();
    }

    /**
     * Returns a fresh as-of observation, or empty before history/after expiry. The
     * retained range and decision boundary are captured in one series read scope,
     * so concurrent eviction cannot substitute a later bar's timestamp. Evicted
     * indices are empty rather than re-anchored, which would read a later bar's
     * time.
     *
     * @throws IndexOutOfBoundsException for a negative index or one beyond the
     *                                   series end
     * @since 0.28.1
     */
    @Override
    public Optional<OrderBook> getValue(int index) {
        BarSeries series = getBarSeries();
        Instant cutoff = series.withReadLock(() -> {
            if (index < 0 || index > series.getEndIndex()) {
                throw new IndexOutOfBoundsException("bar index outside series range: " + index);
            }
            if (series.isEmpty() || index < series.getBeginIndex()) {
                return null;
            }
            return boundary(series.getBar(index));
        });
        if (cutoff == null) {
            return Optional.empty();
        }
        OrderBook selected;
        lock.readLock().lock();
        try {
            int low = 0;
            int high = observations.size();
            while (low < high) {
                int middle = low + (high - low) / 2;
                if (observations.get(middle).getMetadata().availableTime().isAfter(cutoff)) {
                    high = middle;
                } else {
                    low = middle + 1;
                }
            }
            if (low == 0) {
                return Optional.empty();
            }
            selected = observations.get(low - 1);
        } finally {
            lock.readLock().unlock();
        }
        return Duration.between(selected.getMetadata().availableTime(), cutoff).compareTo(maximumAge) <= 0
                ? Optional.of(selected)
                : Optional.empty();
    }

    /**
     * No fixed warm-up; zero does not imply an observation exists at every index.
     *
     * @return zero
     * @since 0.28.1
     */
    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }
}
