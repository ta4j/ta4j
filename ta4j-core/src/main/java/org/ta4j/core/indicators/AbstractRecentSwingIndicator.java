/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Bar;
import org.ta4j.core.Indicator;
import org.ta4j.core.num.Num;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Predicate;

import static org.ta4j.core.num.NaN.NaN;

/**
 * Base class for swing-point indicators that exposes both swing values and
 * confirmed swing indexes.
 * <p>
 * Subclasses implement the swing-detection logic via
 * {@link #detectLatestSwingIndex(int)}. This base class handles caching of
 * swing indexes, purges indexes that fall out of the series window, and
 * provides access to swing-point values through the {@link Indicator} API.
 * Revisionless series validate consumed retained bar values before cached
 * queries and after scanning without the series read lock. A mismatch clears
 * the tracker and its cached source graph before replay; revision-aware history
 * checks remain constant-time. Queries retry until the history observations
 * agree; continuous mutation can prevent completion. Each revisionless history
 * comparison is linear in retained bars. A detector-backed first or replayed
 * scan may perform one such comparison per scanned index, giving quadratic
 * validation work in addition to the detector algorithm's cost.
 *
 * @since 0.20
 */
public abstract class AbstractRecentSwingIndicator extends CachedIndicator<Num> implements RecentSwingIndicator {

    private static final Indicator<?>[] NO_ADDITIONAL_SOURCES = new Indicator<?>[0];

    private final Indicator<Num> priceIndicator;
    private final transient SwingPointTracker swingPoints;
    private final transient int unstableBars;

    /**
     * Creates a swing indicator that uses only its price source.
     *
     * @param priceIndicator the price indicator used to fetch swing values
     * @param unstableBars   number of unstable bars
     */
    protected AbstractRecentSwingIndicator(Indicator<Num> priceIndicator, int unstableBars) {
        this(priceIndicator, unstableBars, NO_ADDITIONAL_SOURCES);
    }

    /**
     * Constructor.
     *
     * @param priceIndicator   the price indicator used to fetch swing values
     * @param unstableBars     number of unstable bars
     * @param sourceIndicators additional direct sources used to identify swings
     */
    protected AbstractRecentSwingIndicator(Indicator<Num> priceIndicator, int unstableBars,
            Indicator<?>... sourceIndicators) {
        super(priceIndicator, sourceIndicators);
        this.priceIndicator = Objects.requireNonNull(priceIndicator, "priceIndicator cannot be null");
        this.unstableBars = Math.max(0, unstableBars);
        final BarSeries series = Objects.requireNonNull(priceIndicator.getBarSeries(),
                "priceIndicator.getBarSeries() cannot be null");
        this.swingPoints = new SwingPointTracker(this::detectLatestSwingIndex, series);
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Validates the tracker even on an outer-cache hit and verifies the consumed
     * history again after fetching the swing value.
     *
     * @since 0.25.1
     */
    @Override
    public Num getValue(int index) {
        final BarSeries series = getBarSeries();
        final TransientScope scope = enterTransientScope();
        final boolean outerTainted = scope.tainted;
        scope.tainted = false;
        try {
            for (int attempt = 0;; attempt++) {
                if (seriesChangeRetriesExhausted(attempt)) {
                    return NaN;
                }
                final HistorySnapshot before = series
                        .withReadLock(() -> HistorySnapshot.capture(series, series.getEndIndex()));
                swingPoints.getLatestSwingIndex(index);
                final Num value = super.getValue(index);
                if (scope.tainted) {
                    return NaN;
                }
                if (series.withReadLock(() -> before.matches(series))) {
                    return value;
                }
            }
        } finally {
            scope.tainted = outerTainted || scope.tainted;
            exitTransientScope(scope);
        }
    }

    @Override
    public final int getLatestSwingIndex(int index) {
        return swingPoints.getLatestSwingIndex(index);
    }

    @Override
    public final int getLatestSwingConfirmationIndex(int index) {
        return swingPoints.getLatestSwingConfirmationIndex(index);
    }

    @Override
    public final List<Integer> getSwingPointIndexesUpTo(int index) {
        return swingPoints.getSwingPointIndexes(Integer.MIN_VALUE, index);
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Copies only the requested swings: the bounds are found by binary search, so
     * the cost depends on the number of returned swings, not on the length of the
     * history.
     *
     * @since 0.31.2
     */
    @Override
    public final List<Integer> getSwingPointIndexesBetween(int fromIndex, int index) {
        return swingPoints.getSwingPointIndexes(fromIndex, index);
    }

    @Override
    public final List<Integer> getSwingPointIndexes() {
        final BarSeries series = getBarSeries();
        return swingPoints.getSwingPointIndexes(Integer.MIN_VALUE, series.getEndIndex());
    }

    /**
     * Whether the current thread holds the swing-point tracker monitor.
     *
     * <p>
     * Package-private for lock-order regression verification.
     *
     * @return {@code true} when the tracker monitor is held by the current thread
     */
    final boolean holdsSwingPointTrackerMonitor() {
        return Thread.holdsLock(swingPoints);
    }

    @Override
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    @Override
    public int getCountOfUnstableBars() {
        return unstableBars;
    }

    @Override
    protected Num calculate(int index) {
        final BarSeries series = getBarSeries();
        final int beginIndex = series.getBeginIndex();
        final int endIndex = series.getEndIndex();
        if (index < beginIndex || index > endIndex) {
            return NaN;
        }
        final int swingIndex = getLatestSwingIndex(index);
        if (isResultTransient()) {
            return NaN;
        }
        if (swingIndex < beginIndex) {
            return NaN;
        }
        final Num swingValue = priceIndicator.getValue(swingIndex);
        return Num.isNaNOrNull(swingValue) ? NaN : swingValue;
    }

    /**
     * Returns the most recent confirmed swing point index that can be evaluated
     * using data up to the given index.
     *
     * @param index the current evaluation index
     * @return the latest confirmed swing index (monotonic, never exceeding the
     *         current {@code index}) or {@code -1} if no swing can be confirmed
     *         yet. Implementations should not move backwards once a swing is
     *         confirmed for a given window; use {@link #purgeOnNegativeDetection()}
     *         when a subclass needs to invalidate stale swings.
     */
    protected abstract int detectLatestSwingIndex(int index);

    /**
     * Whether a negative swing detection ({@code -1}) should clear previously
     * confirmed swings. Subclasses that invalidate stale swings (for example, when
     * a plateau grows beyond an equality allowance) can override to return
     * {@code true}. Default is {@code false}, so negative detections simply skip
     * adding a swing.
     *
     * @return {@code true} if negative detections should purge recorded swings
     */
    protected boolean purgeOnNegativeDetection() {
        return false;
    }

    private final class SwingPointTracker {
        private final IntFunction<Integer> swingIndexDetector;
        private final BarSeries series;
        private final List<ConfirmedSwing> confirmedSwings = new ArrayList<>();
        private int lastScannedIndex = Integer.MIN_VALUE;
        private long observedRevision;
        private int observedEndIndex;
        private int observedBeginIndex;
        private Bar observedLastBar;
        private HistorySnapshot observedHistory;
        private boolean sourceInvalidationPending;
        private boolean resetAfterTransientRead;

        private SwingPointTracker(IntFunction<Integer> swingIndexDetector, BarSeries series) {
            this.swingIndexDetector = Objects.requireNonNull(swingIndexDetector, "swingIndexDetector cannot be null");
            this.series = Objects.requireNonNull(series, "series cannot be null");
            this.observedRevision = series.getBarHistoryRevision();
            this.observedEndIndex = series.getEndIndex();
            this.observedBeginIndex = series.getBeginIndex();
            this.observedLastBar = observedRevision < 0L && !series.isEmpty() ? series.getLastBar() : null;
        }

        private int getLatestSwingIndex(int index) {
            for (int attempt = 0; retryScan(attempt); attempt++) {
                synchronized (this) {
                    if (!ensureScanned(index)) {
                        final ConfirmedSwing latest = latestSwingAvailableAt(index);
                        return latest == null ? -1 : latest.swingIndex();
                    }
                }
                invalidateCacheAfterHistoryReset(true);
            }
            return -1;
        }

        private int getLatestSwingConfirmationIndex(int index) {
            for (int attempt = 0; retryScan(attempt); attempt++) {
                synchronized (this) {
                    if (!ensureScanned(index)) {
                        final ConfirmedSwing latest = latestSwingAvailableAt(index);
                        return latest == null ? -1 : latest.confirmationIndex();
                    }
                }
                invalidateCacheAfterHistoryReset(true);
            }
            return -1;
        }

        private List<Integer> getSwingPointIndexes(int fromIndex, int index) {
            for (int attempt = 0; retryScan(attempt); attempt++) {
                synchronized (this) {
                    if (!ensureScanned(index)) {
                        return swingIndexesBetween(fromIndex, index);
                    }
                }
                invalidateCacheAfterHistoryReset(true);
            }
            return List.of();
        }

        /**
         * Swings are appended in scan order and removed only from either end, so both
         * their swing indexes and their confirmation indexes ascend.
         */
        private List<Integer> swingIndexesBetween(int fromIndex, int index) {
            final int end = firstSwingWhere(swing -> swing.confirmationIndex() > index);
            final int start = firstSwingWhere(swing -> swing.swingIndex() >= fromIndex);
            if (start >= end) {
                return List.of();
            }
            final List<Integer> swingIndexes = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                swingIndexes.add(confirmedSwings.get(i).swingIndex());
            }
            return Collections.unmodifiableList(swingIndexes);
        }

        /**
         * Position of the first swing that satisfies a condition which, once true,
         * stays true for all later swings; the size if no swing satisfies it.
         */
        private int firstSwingWhere(Predicate<ConfirmedSwing> condition) {
            int low = 0;
            int high = confirmedSwings.size();
            while (low < high) {
                final int middle = (low + high) >>> 1;
                if (condition.test(confirmedSwings.get(middle))) {
                    high = middle;
                } else {
                    low = middle + 1;
                }
            }
            return low;
        }

        /**
         * A scan that read a transient value before history changed is not retried: a
         * detector that gave up on changing history would only give up again.
         */
        private boolean retryScan(int attempt) {
            final boolean transientReset;
            synchronized (this) {
                transientReset = resetAfterTransientRead;
                resetAfterTransientRead = false;
            }
            if (transientReset) {
                markResultTransient();
                return false;
            }
            return !seriesChangeRetriesExhausted(attempt);
        }

        /**
         * Invalidates the outer cache only after releasing this tracker monitor. Cache
         * calculations acquire the outer cache lock before querying this tracker.
         *
         * @param historyReset whether the tracker was reset for changed history
         */
        private void invalidateCacheAfterHistoryReset(boolean historyReset) {
            if (historyReset) {
                if (series.getBarHistoryRevision() < 0L) {
                    AbstractRecentSwingIndicator.this.invalidateCacheIncludingDependencies();
                } else {
                    AbstractRecentSwingIndicator.this.invalidateCache();
                }
                synchronized (this) {
                    sourceInvalidationPending = false;
                }
            }
        }

        private ConfirmedSwing latestSwingAvailableAt(int index) {
            for (int i = confirmedSwings.size() - 1; i >= 0; i--) {
                final ConfirmedSwing candidate = confirmedSwings.get(i);
                if (candidate.confirmationIndex() <= index) {
                    return candidate;
                }
            }
            return null;
        }

        private boolean ensureScanned(int index) {
            if (sourceInvalidationPending || resetIfHistoryChanged()) {
                sourceInvalidationPending = true;
                return true;
            }
            final int beginIndex = series.getBeginIndex();
            final int endIndex = series.getEndIndex();
            purgeOutOfRange(beginIndex);
            if (index < beginIndex || beginIndex > endIndex) {
                return false;
            }
            final int targetIndex = Math.min(index, endIndex);
            if (lastScannedIndex < beginIndex - 1) {
                lastScannedIndex = beginIndex - 1;
            }
            if (targetIndex <= lastScannedIndex) {
                return false;
            }
            if (series.getBarHistoryRevision() < 0L && observedHistory != null
                    && targetIndex > observedHistory.endIndex()) {
                // Public price-source readers may have cached new bars before the
                // tracker observes them. Clear those sources before consuming the
                // extension, while preserving confirmed swings from the unchanged
                // prefix. Pin values first so a mutation during invalidation still
                // causes the normal full reset on the next iteration.
                observedHistory = series.withReadLock(() -> HistorySnapshot.capture(series, series.getEndIndex()));
                sourceInvalidationPending = true;
                return true;
            }
            final HistorySnapshot before = series.withReadLock(() -> HistorySnapshot.capture(series, endIndex));
            final long firstIndex = Math.max((long) beginIndex, (long) lastScannedIndex + 1L);
            int scannedThrough = targetIndex;
            boolean transientRead = false;
            for (long currentIndex = firstIndex; currentIndex <= targetIndex; currentIndex++) {
                final int currentBarIndex = (int) currentIndex;
                final int swingIndex;
                try {
                    swingIndex = readNonTransient(swingIndexDetector, currentBarIndex);
                } catch (TransientValueException unavailable) {
                    scannedThrough = currentBarIndex - 1;
                    transientRead = true;
                    break;
                }
                if (swingIndex < 0) {
                    if (purgeOnNegativeDetection()) {
                        confirmedSwings.clear();
                    }
                    continue;
                }
                final boolean validSwing = swingIndex >= beginIndex && swingIndex <= currentBarIndex;
                if (!validSwing) {
                    continue;
                }
                while (!confirmedSwings.isEmpty()
                        && confirmedSwings.get(confirmedSwings.size() - 1).swingIndex() > swingIndex) {
                    confirmedSwings.remove(confirmedSwings.size() - 1);
                }
                if (confirmedSwings.isEmpty()
                        || swingIndex > confirmedSwings.get(confirmedSwings.size() - 1).swingIndex()) {
                    confirmedSwings.add(new ConfirmedSwing(swingIndex, currentBarIndex));
                }
            }
            if (!series.withReadLock(() -> before.matches(series))) {
                confirmedSwings.clear();
                lastScannedIndex = Integer.MIN_VALUE;
                observedHistory = null;
                sourceInvalidationPending = true;
                resetAfterTransientRead = transientRead;
                return true;
            }
            lastScannedIndex = scannedThrough;
            observedEndIndex = before.endIndex();
            observedBeginIndex = before.beginIndex();
            observedRevision = before.revision();
            observedLastBar = before.lastBar();
            observedHistory = before;
            return false;
        }

        private boolean resetIfHistoryChanged() {
            return series.withReadLock(this::resetIfHistoryChangedUnderReadLock);
        }

        private boolean resetIfHistoryChangedUnderReadLock() {
            final long currentRevision = series.getBarHistoryRevision();
            final int currentBeginIndex = series.getBeginIndex();
            final int currentEndIndex = series.getEndIndex();
            final Bar currentLastBar = currentRevision < 0L && !series.isEmpty() ? series.getLastBar() : null;
            final boolean trackedRevisionChanged = currentRevision >= 0L && observedRevision >= 0L
                    && currentRevision != observedRevision;
            final boolean fallbackHistoryChanged = currentRevision < 0L && (currentEndIndex < observedEndIndex
                    || currentEndIndex == observedEndIndex && currentLastBar != observedLastBar
                    || observedHistory != null && !observedHistory.retainedValuesMatch(series));
            final boolean retainedRangeChanged = currentBeginIndex != observedBeginIndex;
            final boolean revisionSupportChanged = (currentRevision < 0L) != (observedRevision < 0L);
            if (!trackedRevisionChanged && !fallbackHistoryChanged && !retainedRangeChanged
                    && !revisionSupportChanged) {
                observedRevision = currentRevision;
                observedBeginIndex = currentBeginIndex;
                observedEndIndex = currentEndIndex;
                observedLastBar = currentLastBar;
                return false;
            }
            confirmedSwings.clear();
            lastScannedIndex = Integer.MIN_VALUE;
            observedHistory = null;
            observedRevision = currentRevision;
            observedBeginIndex = currentBeginIndex;
            observedEndIndex = currentEndIndex;
            observedLastBar = currentLastBar;
            return true;
        }

        private void purgeOutOfRange(int beginIndex) {
            if (confirmedSwings.isEmpty()) {
                return;
            }
            int firstRetained = 0;
            while (firstRetained < confirmedSwings.size()
                    && confirmedSwings.get(firstRetained).swingIndex() < beginIndex) {
                firstRetained++;
            }
            if (firstRetained > 0) {
                confirmedSwings.subList(0, firstRetained).clear();
            }
        }
    }

    /**
     * A bar-only observation; revision-aware series never allocate value snapshots.
     */
    private record HistorySnapshot(long revision, int beginIndex, int endIndex, Bar lastBar, List<BarState> bars) {
        private static HistorySnapshot capture(BarSeries series, int targetIndex) {
            final long revision = series.getBarHistoryRevision();
            final int begin = series.getBeginIndex();
            final int end = series.getEndIndex();
            final List<BarState> bars = revision < 0L ? new ArrayList<>() : List.of();
            if (revision < 0L && !series.isEmpty()) {
                for (long i = begin; i <= Math.min(targetIndex, end); i++) {
                    bars.add(BarState.capture(series.getBar((int) i)));
                }
            }
            return new HistorySnapshot(revision, begin, end,
                    revision < 0L && !series.isEmpty() ? series.getLastBar() : null, bars);
        }

        private boolean matches(BarSeries series) {
            return revision == series.getBarHistoryRevision() && beginIndex == series.getBeginIndex()
                    && endIndex == series.getEndIndex() && retainedValuesMatch(series);
        }

        private boolean retainedValuesMatch(BarSeries series) {
            if (revision >= 0L) {
                return true;
            }
            final long last = Math.min((long) beginIndex + bars.size() - 1L, series.getEndIndex());
            for (long i = Math.max(beginIndex, series.getBeginIndex()); i <= last; i++) {
                if (!bars.get((int) (i - beginIndex)).equals(BarState.capture(series.getBar((int) i)))) {
                    return false;
                }
            }
            return true;
        }
    }

    private record BarState(Num open, Num high, Num low, Num close, Num volume, Num amount, long trades,
            Duration period, Instant begin, Instant end) {
        private static BarState capture(Bar bar) {
            return new BarState(bar.getOpenPrice(), bar.getHighPrice(), bar.getLowPrice(), bar.getClosePrice(),
                    bar.getVolume(), bar.getAmount(), bar.getTrades(), bar.getTimePeriod(), bar.getBeginTime(),
                    bar.getEndTime());
        }
    }

    private record ConfirmedSwing(int swingIndex, int confirmationIndex) {
    }
}
