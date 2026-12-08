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
import org.ta4j.core.indicators.CachedIndicator;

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
 * observations select the same books. Appends are visible to every indicator
 * composed on this one, and observations that no retained bar can select any
 * longer are dropped as the series evicts bars.
 *
 * <p>
 * A lookup at a boundary no observation has passed yet may still change with
 * the next append, so it is marked transient (see {@link CachedIndicator}):
 * cached indicators composed on this one recompute it instead of keeping a
 * stale value. Settled lookups are final and cacheable.
 *
 * <p>
 * Storage is O(retained observations × retained depth); lookup uses O(log
 * observations) comparisons. Append at the cadence lookups need (for example
 * one snapshot per bar boundary), not per exchange update: observations newer
 * than the last bar's boundary are kept until a bar can select or pass them.
 * Bar boundaries are read on every call. Configuration JSON/expression
 * reconstruction cannot bind this external dataset.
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
    private int head;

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
        OrderBook previous = null;
        for (OrderBook observation : observations) {
            BaseOrderBook book = validated(series, previous, observation);
            previous = book;
            frozen.add(book);
        }
        return frozen;
    }

    private static BaseOrderBook validated(BarSeries series, OrderBook previous, OrderBook observation) {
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
        if (!series.numFactory().produces(book.numFactory().zero())) {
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
     * <p>
     * Observations that no retained bar can select any longer, because a newer one
     * is available at the earliest retained decision boundary, are dropped. They
     * are not restored if the series is later cleared and restarted at an earlier
     * time. With {@link BarTime#BEGIN} the earliest boundary is found by scanning
     * the retained bars, because opening times need not increase.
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
        BarSeries series = getBarSeries();
        Instant firstBoundary = series.withReadLock(() -> earliestRetainedBoundary(series));
        lock.writeLock().lock();
        try {
            OrderBook previous = observations.isEmpty() ? null : observations.getLast();
            observations.add(validated(series, previous, observation));
            if (firstBoundary != null) {
                evictUnreachable(firstBoundary);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Closing times strictly increase along a series, so the first retained bar has
     * the earliest END boundary. Opening times need not, so BEGIN scans.
     */
    private Instant earliestRetainedBoundary(BarSeries series) {
        if (series.isEmpty()) {
            return null;
        }
        if (barTime == BarTime.END) {
            return series.getBar(series.getBeginIndex()).getEndTime();
        }
        Instant earliest = null;
        for (int index = series.getBeginIndex(); index <= series.getEndIndex(); index++) {
            Instant begin = series.getBar(index).getBeginTime();
            if (earliest == null || begin.isBefore(earliest)) {
                earliest = begin;
            }
        }
        return earliest;
    }

    /**
     * Drops observations superseded at the earliest retained boundary. Every
     * retained bar's boundary is at or after it, so none can select them.
     */
    private void evictUnreachable(Instant firstBoundary) {
        while (head + 1 < observations.size()
                && !observations.get(head + 1).getMetadata().availableTime().isAfter(firstBoundary)) {
            head++;
        }
        if (head > 0 && head >= observations.size() / 2) {
            observations.subList(0, head).clear();
            head = 0;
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
     * time. An empty search is confirmed against a freshly captured boundary, so a
     * bar replaced during the lookup is searched again at its new boundary.
     *
     * @throws IndexOutOfBoundsException for a negative index or one beyond the
     *                                   series end
     * @since 0.28.1
     */
    @Override
    public Optional<OrderBook> getValue(int index) {
        BarSeries series = getBarSeries();
        Instant cutoff = boundaryAt(series, index);
        while (cutoff != null) {
            OrderBook selected;
            lock.readLock().lock();
            try {
                int low = head;
                int high = observations.size();
                while (low < high) {
                    int middle = low + (high - low) / 2;
                    if (observations.get(middle).getMetadata().availableTime().isAfter(cutoff)) {
                        high = middle;
                    } else {
                        low = middle + 1;
                    }
                }
                if (low == observations.size()) {
                    // No observation after the boundary yet: a later append available at
                    // or before it would change this answer, so no cache may keep it.
                    Transience.mark();
                }
                selected = low == head ? null : observations.get(low - 1);
            } finally {
                lock.readLock().unlock();
            }
            if (selected != null) {
                return Duration.between(selected.getMetadata().availableTime(), cutoff).compareTo(maximumAge) <= 0
                        ? Optional.of(selected)
                        : Optional.empty();
            }
            // Empty may come from a replaced bar whose new boundary pruned the books the
            // captured one needed; only an unchanged boundary makes it a real answer.
            Instant current = boundaryAt(series, index);
            if (cutoff.equals(current)) {
                return Optional.empty();
            }
            cutoff = current;
        }
        return Optional.empty();
    }

    /**
     * Captures the retained range check and decision boundary in one series read
     * scope.
     */
    private Instant boundaryAt(BarSeries series, int index) {
        return series.withReadLock(() -> {
            if (index < 0 || index > series.getEndIndex()) {
                throw new IndexOutOfBoundsException("bar index outside series range: " + index);
            }
            if (series.isEmpty() || index < series.getBeginIndex()) {
                return null;
            }
            return boundary(series.getBar(index));
        });
    }

    /**
     * Gives this non-cached source access to {@link CachedIndicator}'s transient
     * marking, so cached compositions recompute values a later append can change.
     * Never instantiated.
     */
    private abstract static class Transience extends CachedIndicator<Object> {
        private Transience(BarSeries series) {
            super(series);
        }

        static void mark() {
            markResultTransient();
        }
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
