/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import java.io.Serial;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BarSeries.BarSeriesChangeSnapshot;
import org.ta4j.core.ConcurrentBarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.num.Num;

/**
 * Cached {@link Indicator indicator}.
 *
 * <p>
 * Caches the calculated results of the indicator to avoid calculating the same
 * index of the indicator twice. The caching drastically speeds up access to
 * indicator values. Caching is especially recommended when indicators calculate
 * their values based on the values of other indicators. Such nested indicators
 * can call {@link #getValue(int)} multiple times without the need to
 * {@link #calculate(int)} again.
 *
 * <p>
 * This implementation uses a ring buffer for O(1) eviction when
 * {@code maximumBarCount} is set, and read-optimized locking for better
 * concurrency on cache hits.
 *
 * <p>
 * When the current series capacity is smaller than
 * {@link #getCountOfUnstableBars()}, the next value read logs an advisory
 * warning once per instance and distinct capacity, including capacities
 * configured after construction. Equality does not warn. The warning does not
 * block continued values, change warm-up results or reconstruct discarded raw
 * inputs. Recursive indicators must be read continuously while their required
 * inputs are available to preserve their seeded history.
 *
 * <h2>Thread Safety</h2>
 * <p>
 * This class is thread-safe. Concurrent reads of cached values are optimized
 * via a lock-free fast path with seqlock-style validation. Cache misses and
 * mutations acquire appropriate locks. The implementation is reentrant,
 * allowing recursive indicators to call {@link #getValue(int)} from within
 * {@link #calculate(int)} without deadlocking.
 *
 * <p>
 * <strong>Note:</strong> Unlike previous versions, this class no longer uses
 * {@code synchronized} methods for external locking purposes. Code that relied
 * on synchronizing on indicator instances for atomicity guarantees must be
 * updated to use explicit external synchronization.
 */
public abstract class CachedIndicator<T> extends AbstractIndicator<T> {

    /**
     * Attempts an optimistic recomputation makes before it gives up on a series
     * whose head or history keeps changing underneath it.
     *
     * @since 0.30.2
     */
    protected static final int MAX_SERIES_CHANGE_RETRIES = 1_000;

    /**
     * Maximum time (in milliseconds) to wait for a concurrent last-bar computation
     * to complete before computing independently. This prevents indefinite hangs if
     * the owning thread dies or encounters an unexpected issue.
     */
    private static final long LAST_BAR_WAIT_TIMEOUT_MS = 5000;

    /** The ring-buffer backed cache. */
    private final CachedBuffer<T> cache;
    private final long lastBarWaitTimeoutMs;
    private final AtomicReference<BarSeriesChangeSnapshot> observedSeriesSnapshot;
    /**
     * Shared empty source array for indicators constructed directly from a
     * {@link BarSeries}.
     */
    private static final Indicator<?>[] NO_SOURCES = new Indicator<?>[0];

    private static final DependencyObservation[] NO_OBSERVATIONS = new DependencyObservation[0];

    /**
     * Per-thread source traversal context. It preserves virtual cache-floor
     * overrides while nested base cached indicators share their visited set.
     */
    private static final ThreadLocal<Set<Indicator<?>>> HEAD_ADVANCE_VISITED = new ThreadLocal<>();

    /**
     * Per-thread series whose head advance is being reconciled, or {@code null}
     * when unknown. An explicit full-invalidation hook declares a discontinuity on
     * the hooked indicator's own series, so it is honored only when that series is
     * the one that advanced.
     */
    private static final ThreadLocal<BarSeries> HEAD_ADVANCED_SERIES = new ThreadLocal<>();

    /**
     * The source indicators whose full-tail invalidations propagate to this
     * indicator on head advance (see
     * {@link #minimumCacheableIndexAfterHeadAdvance(int)}). Empty when constructed
     * directly from a {@link BarSeries}.
     */
    private final Indicator<?>[] sourceIndicators;

    /**
     * Source lookback frontier, traversing recursive sources and non-cached
     * delegates to their inputs, and stopping at non-recursive cached policy
     * owners.
     */
    private final Indicator<?>[] sourceLookbackIndicators;

    /**
     * Cross-series dependencies grouped by their backing series, observed so a
     * change to a dependency series - and not only to this indicator's own series -
     * invalidates cached values computed from the previous dependency state (see
     * {@link #synchronizeCacheWithSeries(BarSeries)}). Empty when every dependency
     * is backed by this indicator's own series.
     */
    private final ObservedSeries[] observedDependencySeries;

    private final IntFunction<T> calculator = this::calculateTracked;
    private final IntConsumer computedIndexRecorder = this::updateHighestResultIndex;

    private static final AtomicIntegerFieldUpdater<CachedIndicator> HIGHEST_RESULT_INDEX_UPDATER = AtomicIntegerFieldUpdater
            .newUpdater(CachedIndicator.class, "highestResultIndex");

    /**
     * Should always be the index of the last (calculated) result in the cache.
     * Exposed for subclass access (e.g., RecursiveCachedIndicator).
     */
    protected volatile int highestResultIndex = -1;

    /** Lock protecting the last-bar cache check+compute sequence. */
    private final Object lastBarLock = new Object();

    // Last-bar caching state
    private boolean lastBarComputationInProgress;
    private int lastBarComputationIndex = -1;
    private long lastBarCacheInvalidationCount;
    private volatile LastBarState lastBarState;
    private volatile T lastBarCachedResult;
    private volatile int lastBarCachedIndex = -1;

    // First-available-bar caching state (for indices < removedBarsCount)
    private final Object firstBarLock = new Object();
    private volatile int firstBarCachedRemovedBarsCount = -1;
    private volatile boolean firstBarHasCachedResult;
    private volatile T firstBarCachedResult;

    /** Diagnostic state, unrelated to the indicator's serialized configuration. */
    private transient Set<Integer> warnedMaximumBarCounts;
    private transient volatile int lastWarnedMaximumBarCount;

    private static boolean equalsNum(Num left, Num right) {
        return left == right || (left != null && left.equals(right));
    }

    /**
     * Constructor.
     *
     * @param series the bar series
     */
    protected CachedIndicator(BarSeries series) {
        this(validatedConfig(series, LAST_BAR_WAIT_TIMEOUT_MS), NO_SOURCES);
    }

    CachedIndicator(BarSeries series, long lastBarWaitTimeoutMs) {
        this(validatedConfig(series, lastBarWaitTimeoutMs), NO_SOURCES);
    }

    private CachedIndicator(Config config, Indicator<?>[] sourceIndicators) {
        super(config.series());
        final BarSeriesChangeSnapshot snapshot = config.snapshot();
        this.cache = CachedBuffer.of(snapshot.maximumBarCount());
        this.lastBarWaitTimeoutMs = config.lastBarWaitTimeoutMs();
        this.observedSeriesSnapshot = new AtomicReference<>(snapshot);
        this.sourceIndicators = sourceIndicators;
        this.sourceLookbackIndicators = collectSourceLookbackIndicators(sourceIndicators);
        this.observedDependencySeries = collectObservedDependencySeries(config.series(), sourceIndicators);
    }

    private static Indicator<?>[] collectSourceLookbackIndicators(Indicator<?>[] sources) {
        if (sources.length == 0) {
            return NO_SOURCES;
        }
        List<Indicator<?>> frontier = new ArrayList<>();
        Set<Indicator<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Indicator<?>> pending = new ArrayDeque<>();
        Collections.addAll(pending, sources);
        while (!pending.isEmpty()) {
            Indicator<?> source = pending.removeLast();
            if (!visited.add(source)) {
                continue;
            }
            if (source instanceof CachedIndicator<?> cached && !cached.hasRecursiveDependencies()) {
                frontier.add(source);
                continue;
            }
            List<Indicator<?>> dependencies = source.getDependencies();
            // Non-cached delegates have no retained window of their own. Their
            // inherited warm-up counts must not override live recursive inputs.
            if (source instanceof CachedIndicator<?> || dependencies.isEmpty()) {
                frontier.add(source);
            }
            for (Indicator<?> dependency : dependencies) {
                pending.addLast(dependency);
            }
        }
        return frontier.toArray(NO_SOURCES);
    }

    private static Config validatedConfig(BarSeries series, long lastBarWaitTimeoutMs) {
        if (lastBarWaitTimeoutMs <= 0) {
            throw new IllegalArgumentException("Last-bar wait timeout must be positive");
        }
        final BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(-1L);
        if (snapshot.maximumBarCount() <= 0) {
            throw new IllegalArgumentException("Maximum bar count must be strictly positive");
        }
        return new Config(series, snapshot, lastBarWaitTimeoutMs);
    }

    /**
     * Groups every source graph node by its backing series, dropping nodes backed
     * by {@code backingSeries} itself (those are reconciled through the main series
     * snapshot path). The walk traverses {@link Indicator#getDependencies()}
     * iteratively, so a cross-series source hidden behind an intermediate wrapper
     * still produces an observation. Series objects are unwrapped before identity
     * grouping, so a source's read-only view of the backing series remains on the
     * main snapshot path. Distinct series that compare equal must not merge their
     * observations.
     */
    private static ObservedSeries[] collectObservedDependencySeries(BarSeries backingSeries,
            Indicator<?>[] sourceIndicators) {
        BarSeries unwrappedBackingSeries = AbstractIndicator.unwrapBarSeries(backingSeries);
        List<ObservedSeries> observed = new ArrayList<>(sourceIndicators.length);
        Set<Indicator<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Indicator<?>> pendingSources = new ArrayDeque<>();
        for (Indicator<?> source : sourceIndicators) {
            pendingSources.addLast(source);
        }
        while (!pendingSources.isEmpty()) {
            Indicator<?> source = pendingSources.removeLast();
            if (!visited.add(source)) {
                continue;
            }
            BarSeries sourceSeries = AbstractIndicator.unwrapBarSeries(source.getBarSeries());
            if (sourceSeries != unwrappedBackingSeries) {
                ObservedSeries group = findBySeriesIdentity(observed, sourceSeries);
                if (group == null) {
                    group = new ObservedSeries(sourceSeries);
                    observed.add(group);
                }
            }
            for (Indicator<?> dependency : source.getDependencies()) {
                pendingSources.addLast(dependency);
            }
        }
        return observed.toArray(new ObservedSeries[0]);
    }

    private static ObservedSeries findBySeriesIdentity(List<ObservedSeries> observed, BarSeries series) {
        for (ObservedSeries group : observed) {
            if (group.series == series) {
                return group;
            }
        }
        return null;
    }

    /**
     * One cross-series dependency observation: the dependency series and the last
     * applied structural and last-bar state, kept in a CAS-updatable reference.
     */
    private static final class ObservedSeries {
        @Serial
        private static final long serialVersionUID = 1L;
        private final BarSeries series;
        private final AtomicReference<ObservedSeriesState> observedState;

        ObservedSeries(BarSeries series) {
            this.series = series;
            this.observedState = new AtomicReference<>(ObservedSeriesState.capture(series, -1L));
        }
    }

    private record ObservedSeriesState(BarSeriesChangeSnapshot snapshot, LastBarState lastBar) {

        private static ObservedSeriesState capture(BarSeries series, long sinceRevision) {
            BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(sinceRevision);
            return new ObservedSeriesState(snapshot, LastBarState.capture(series, snapshot.endIndex()));
        }

        private boolean unchangedThrough(int index, ObservedSeriesState current) {
            if (lastBar == null || current.lastBar == null) {
                return false;
            }
            if (sameSeriesState(snapshot, current.snapshot)) {
                return lastBar.isSameAs(current.lastBar);
            }
            // An append past the requested window is harmless only if it kept
            // the previous terminal bar and did not revise or prune history.
            return snapshot.endIndex() >= index && current.snapshot.endIndex() > snapshot.endIndex()
                    && snapshot.revision() == current.snapshot.revision()
                    && snapshot.removedThroughIndex() == current.snapshot.removedThroughIndex()
                    && snapshot.maximumBarCount() == current.snapshot.maximumBarCount() && lastBar.isIntact();
        }
    }

    /**
     * Identifies a dependency's mutable last bar. Bar mutations do not publish a
     * {@link BarSeriesChangeSnapshot}, so cross-series observations retain this
     * fingerprint alongside the structural snapshot.
     */
    private record LastBarState(Bar bar, long tradeCount, Num openPrice, Num highPrice, Num lowPrice, Num closePrice,
            Num volume, Num amount) {

        private static LastBarState capture(BarSeries series, int endIndex) {
            if (endIndex < 0) {
                return new LastBarState(null, 0L, null, null, null, null, null, null);
            }
            Bar bar;
            try {
                // An append can move the terminal index after the snapshot.
                bar = series.getBar(endIndex);
            } catch (IndexOutOfBoundsException cleared) {
                // The series can be cleared after the non-empty snapshot.
                return null;
            }
            try {
                return new LastBarState(bar, bar.getTrades(), bar.getOpenPrice(), bar.getHighPrice(), bar.getLowPrice(),
                        bar.getClosePrice(), bar.getVolume(), bar.getAmount());
            } catch (RuntimeException uncapturable) {
                // A bar whose accessors throw (e.g. a non-finite mock with a null
                // field) cannot be fingerprinted. Returning null tells callers the
                // state is unknown: never serve a last-bar cache hit and treat the
                // dependency as changed.
                return null;
            }
        }

        private boolean isSameAs(LastBarState other) {
            return other != null && bar == other.bar && tradeCount == other.tradeCount
                    && equalsNum(openPrice, other.openPrice) && equalsNum(highPrice, other.highPrice)
                    && equalsNum(lowPrice, other.lowPrice) && equalsNum(closePrice, other.closePrice)
                    && equalsNum(volume, other.volume) && equalsNum(amount, other.amount);
        }

        /**
         * Whether the retained bar still carries the captured fingerprint. A bar
         * displaced from the terminal position that fails this check was mutated after
         * capture, so values computed from its pre-mutation state are stale.
         */
        private boolean isIntact() {
            return bar == null || (bar.getTrades() == tradeCount && equalsNum(openPrice, bar.getOpenPrice())
                    && equalsNum(highPrice, bar.getHighPrice()) && equalsNum(lowPrice, bar.getLowPrice())
                    && equalsNum(closePrice, bar.getClosePrice()) && equalsNum(volume, bar.getVolume())
                    && equalsNum(amount, bar.getAmount()));
        }
    }

    /**
     * Constructor.
     *
     * @param indicator a related indicator (with a bar series); retained so
     *                  full-tail invalidations propagate to this indicator
     */
    protected CachedIndicator(Indicator<?> indicator) {
        this(validatedConfig(indicator, LAST_BAR_WAIT_TIMEOUT_MS), new Indicator<?>[] { indicator });
    }

    /**
     * Constructor for indicators that read from an array of related indicators.
     *
     * @param sourceIndicators related indicators retained so full-tail
     *                         invalidations propagate to this indicator
     * @since 0.24.2
     */
    protected CachedIndicator(Indicator<?>[] sourceIndicators) {
        this(validatedConfig(sourceIndicators, LAST_BAR_WAIT_TIMEOUT_MS), sourceIndicators);
    }

    /**
     * Constructor for indicators bound to an explicit bar series that also read
     * related indicators.
     *
     * <p>
     * The series becomes this indicator's backing series, so calculations read its
     * bars directly while the dependencies may be backed by a different series.
     * Dependencies are retained so full-tail invalidations propagate to this
     * indicator on head advance.
     *
     * <p>
     * Source changes use their absolute indices directly to invalidate the consumer
     * cache; there is no implicit time or offset mapping. When reading different
     * series at the same index, callers must ensure that index is available in each
     * source and denotes corresponding observations. A
     * {@link org.ta4j.core.BaseBarSeries} returns its first retained bar for a
     * nonnegative index whose bar was removed; this can introduce look-ahead data.
     * Different retained heads, capacities, or end indices do not by themselves
     * imply incompatible coordinates, and equal ranges do not prove correspondence.
     *
     * @param series       the backing bar series
     * @param dependencies related indicators retained so full-tail invalidations
     *                     propagate to this indicator
     * @since 0.24.2
     */
    protected CachedIndicator(BarSeries series, Indicator<?>... dependencies) {
        this(validatedConfig(Objects.requireNonNull(series, "series"), LAST_BAR_WAIT_TIMEOUT_MS),
                validatedDependencies(dependencies));
    }

    private static Indicator<?>[] validatedDependencies(Indicator<?>... dependencies) {
        Indicator<?>[] validated = Objects.requireNonNull(dependencies, "dependencies");
        for (Indicator<?> dependency : validated) {
            Objects.requireNonNull(dependency, "dependency");
        }
        return validated;
    }

    /**
     * Constructor for indicators that read from several related indicators.
     *
     * @param firstSource       a related indicator (with a bar series); retained so
     *                          full-tail invalidations propagate to this indicator
     * @param additionalSources further related indicators retained for the same
     *                          propagation
     * @since 0.24.2
     */
    protected CachedIndicator(Indicator<?> firstSource, Indicator<?>... additionalSources) {
        this(validatedConfig(firstSource, additionalSources, LAST_BAR_WAIT_TIMEOUT_MS),
                flattened(firstSource, additionalSources));
    }

    private static Indicator<?>[] flattened(Indicator<?> firstSource, Indicator<?>[] additionalSources) {
        Indicator<?>[] sources = new Indicator<?>[additionalSources.length + 1];
        sources[0] = firstSource;
        System.arraycopy(additionalSources, 0, sources, 1, additionalSources.length);
        return sources;
    }

    /**
     * Returns the source indicators this indicator reads, in registration order.
     * Full-tail invalidations propagate through these sources on series head
     * advance, so reporting them keeps dependency traversal truthful.
     *
     * @return the registered source indicators; empty when constructed directly
     *         from a {@link BarSeries}
     * @since 0.24.2
     */
    @Override
    public List<Indicator<?>> getDependencies() {
        return List.<Indicator<?>>of(sourceIndicators);
    }

    private record Config(BarSeries series, BarSeriesChangeSnapshot snapshot, long lastBarWaitTimeoutMs) {
    }

    private static Config validatedConfig(Indicator<?> indicator, long lastBarWaitTimeoutMs) {
        return validatedConfig(Objects.requireNonNull(indicator, "indicator").getBarSeries(), lastBarWaitTimeoutMs);
    }

    private static Config validatedConfig(Indicator<?>[] sourceIndicators, long lastBarWaitTimeoutMs) {
        Indicator<?>[] nonNullSourceIndicators = Objects.requireNonNull(sourceIndicators, "sourceIndicators");
        return validatedConfig(nonNullSourceIndicators[0], nonNullSourceIndicators, lastBarWaitTimeoutMs);
    }

    private static Config validatedConfig(Indicator<?> firstSource, Indicator<?>[] additionalSources,
            long lastBarWaitTimeoutMs) {
        // The existing validator requires a second source. Reusing the first
        // source validates every registered source without copying the varargs.
        return validatedConfig(IndicatorUtils.requireSameSeries(firstSource, firstSource, additionalSources),
                lastBarWaitTimeoutMs);
    }

    /**
     * @param index the bar index
     * @return the value of the indicator
     */
    protected abstract T calculate(int index);

    @Override
    public T getValue(int index) {
        BarSeries series = getBarSeries();
        BarSeriesChangeSnapshot snapshot = synchronizeCacheWithSeries(series);
        T cached = cachedValueOrMiss(index, snapshot);
        if (!isCacheMiss(cached)) {
            return cached;
        }
        TransientScope scope = enterTransientScope();
        try {
            return getValueTracked(index, series, snapshot);
        } catch (TransientResult transientResult) {
            @SuppressWarnings("unchecked")
            T value = (T) transientResult.value;
            return value;
        } finally {
            exitTransientScope(scope);
        }
    }

    /**
     * Marker returned by {@link #cachedValueOrMiss(int, BarSeriesChangeSnapshot)}
     * when the value is not served from the main cache.
     */
    private static final Object CACHE_MISS = new Object();
    private static final Supplier<Object> CACHE_MISS_SUPPLIER = () -> CACHE_MISS;

    /**
     * Serves a cache hit without entering the per-thread transient scope.
     *
     * <p>
     * A hit only reads a stored value: transient values are never stored, and the
     * scope is needed only while a value is calculated (where a transient read can
     * taint it). Skipping the scope on hits saves the {@code ThreadLocal} lookup on
     * the hottest path. Pruned indexes and the last bar keep their dedicated paths,
     * so they always report a miss here.
     *
     * <p>
     * Every {@code getValue} calls this first, so it also emits the short-window
     * warning; {@code getValueTracked} relies on that.
     *
     * @param index    the requested index
     * @param snapshot the series state returned by
     *                 {@link #synchronizeCacheWithSeries(BarSeries)}
     * @return the cached value (possibly {@code null}), or the miss marker
     */
    final T cachedValueOrMiss(int index, BarSeriesChangeSnapshot snapshot) {
        warnIfWindowIsShorterThanUnstablePeriod(snapshot.maximumBarCount());
        if (index <= snapshot.removedThroughIndex() || index == snapshot.endIndex()) {
            return cacheMiss();
        }
        @SuppressWarnings("unchecked")
        Supplier<T> miss = (Supplier<T>) CACHE_MISS_SUPPLIER;
        // No trace logging here: a level check per hit cost measurable CPU in
        // backtests. Computed values are still traced on the calculating path.
        return cache.getOrElse(index, miss);
    }

    /**
     * @param value a value returned by
     *              {@link #cachedValueOrMiss(int, BarSeriesChangeSnapshot)}
     * @return whether it is the miss marker
     */
    static boolean isCacheMiss(Object value) {
        return value == CACHE_MISS;
    }

    @SuppressWarnings("unchecked")
    private static <V> V cacheMiss() {
        return (V) CACHE_MISS;
    }

    private T getValueTracked(int index, BarSeries series, BarSeriesChangeSnapshot snapshot) {
        final int removedBarsCount = snapshot.removedThroughIndex() + 1;
        final int endIndex = snapshot.endIndex();

        T result;
        if (index < removedBarsCount) {
            // Result already removed from cache
            if (log.isTraceEnabled()) {
                log.trace("{}: result from bar {} already removed from cache, use {}-th instead",
                        getClass().getSimpleName(), index, removedBarsCount);
            }
            // Map all pruned indices to zero to avoid recursive backtracking into
            // removed history. calculate(0) for recursive indicators is the base case
            // and does not chase further into negative/removed indexes.
            result = getFirstBarValue(series, removedBarsCount);
        } else if (index == endIndex) {
            // Last bar: use mutation-aware caching
            result = getLastBarValue(index, series);
        } else {
            // Normal case: use the cache
            result = getOrComputeAndCache(index);
        }

        if (log.isTraceEnabled()) {
            log.trace("{}({}): {}", this, index, result);
        }
        return result;
    }

    private void warnIfWindowIsShorterThanUnstablePeriod(int maximumBarCount) {
        if (maximumBarCount == Integer.MAX_VALUE || maximumBarCount == lastWarnedMaximumBarCount
                || !log.isWarnEnabled()) {
            return;
        }
        int unstableBars = getCountOfUnstableBars();
        if (maximumBarCount >= unstableBars) {
            return;
        }
        synchronized (firstBarLock) {
            if (warnedMaximumBarCounts == null) {
                warnedMaximumBarCounts = new HashSet<>();
            }
            lastWarnedMaximumBarCount = maximumBarCount;
            if (!warnedMaximumBarCounts.add(maximumBarCount)) {
                return;
            }
        }
        log.warn("{}: maximumBarCount {} is smaller than unstable bars {}; continued values are not blocked",
                getClass().getName(), maximumBarCount, unstableBars);
    }

    /**
     * Bounds an optimistic retry loop that recomputes a value when the series head
     * or history changes during the computation. Concurrent pruning that never
     * pauses would otherwise keep the reader spinning forever.
     *
     * <p>
     * On exhaustion the caller returns its unavailable value ({@code NaN} for a
     * {@code Num}). When called inside a cached calculation, that calculation is
     * marked transient (see {@link #markResultTransient()}) so the unavailable
     * value is not cached and a later stable read recomputes.
     *
     * @param attempt zero-based number of the attempt about to start
     * @return {@code true} once {@link #MAX_SERIES_CHANGE_RETRIES} attempts have
     *         been made
     * @since 0.30.2
     */
    protected static boolean seriesChangeRetriesExhausted(int attempt) {
        TransientScope scope = TRANSIENT_SCOPE.get();
        if (scope.depth == 0 && attempt == 0) {
            scope.retriesExhausted = false;
        }
        if (attempt < MAX_SERIES_CHANGE_RETRIES && !scope.retriesExhausted) {
            return false;
        }
        // Enclosing retry loops give up too; otherwise nested budgets multiply.
        scope.retriesExhausted = true;
        // Outside any evaluation there is no cache store to suppress.
        if (scope.depth > 0) {
            scope.tainted = true;
        }
        return true;
    }

    /**
     * Reconciles cached state with the latest series revision, retained window, and
     * capacity before a read or recursive prefill.
     *
     * @param series indicator bar series
     * @return the synchronized series snapshot
     * @since 0.24.1
     */
    protected final BarSeriesChangeSnapshot synchronizeCacheWithSeries(BarSeries series) {
        boolean reconciliationRequired = false;
        while (true) {
            BarSeriesChangeSnapshot sinceSnapshot = observedSeriesSnapshot.get();
            BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(sinceSnapshot.revision());

            // Cross-series dependencies are reconciled in the same pass so a
            // dependency-series change invalidates the cache region that may have
            // consumed the previous dependency state, even while this indicator's
            // own series is unchanged. Every observation is CAS-committed after
            // the cache is synchronized; a racing dependency change re-enters the
            // loop and re-applies the idempotent invalidation. Observation must
            // precede the early return below, or a pure dependency change with an
            // unchanged backing series would be missed entirely.
            DependencyObservation[] dependencyObservations = observeDependencySeries();
            boolean dependenciesChanged = false;
            int invalidateFrom = snapshot.earliestChangedIndex();
            if (snapshot.endIndex() > sinceSnapshot.endIndex()) {
                // Values cached above the previous end index (for example a NaN
                // read from an empty series) were computed before those bars
                // existed; appended bars must be recomputed.
                long previousEnd = sinceSnapshot.endIndex();
                invalidateFrom = unionInvalidateFrom(invalidateFrom,
                        previousEnd >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) previousEnd + 1);
            }
            int firstRetainedIndex = snapshot.removedThroughIndex() + 1;
            // When the series head advanced, entries cached at indexes whose
            // preceding window is no longer fully available were computed from
            // bars that have since been removed. Drop them so reads after the
            // advance recompute against the retained window; the eviction floor
            // is chosen by minimumCacheableIndexAfterHeadAdvance(int).
            boolean headAdvanced = snapshot.removedThroughIndex() != sinceSnapshot.removedThroughIndex();
            int minimumCacheableIndex = !headAdvanced ? firstRetainedIndex
                    : minimumCacheableIndexAfterHeadAdvanceOf(series, firstRetainedIndex);
            // The floor contract uses Integer.MAX_VALUE as a sentinel meaning
            // "discard every cached entry". It must never be consumed as an
            // inclusive eviction floor: when the retained window legitimately
            // reaches Integer.MAX_VALUE, a cached entry at that index would
            // otherwise survive both the ring trim and the last-bar cache.
            boolean discardWholeCache = headAdvanced && minimumCacheableIndex == Integer.MAX_VALUE;
            for (DependencyObservation dependencyObservation : dependencyObservations) {
                if (!dependencyObservation.changed()) {
                    continue;
                }
                dependenciesChanged = true;
                invalidateFrom = unionInvalidateFrom(invalidateFrom, dependencyObservation.invalidateFrom());
                int dependencyFloor = dependencyObservation.cacheFloor();
                boolean recursiveHeadAdvance = dependencyObservation.headAdvanced() && hasRecursiveDependencies();
                if (dependencyFloor == Integer.MAX_VALUE && recursiveHeadAdvance) {
                    // An unbounded-history chain keeps its retained values across a
                    // dependency-series head advance exactly as across its own; changed
                    // dependency indexes still invalidate through invalidateFrom. The
                    // floor stays in this indicator's own index space.
                    BarSeries dependencySeries = dependencyObservation.observed.series;
                    dependencyFloor = minimumCacheableIndexAfterHeadAdvanceOf(dependencySeries, firstRetainedIndex);
                }
                if (dependencyFloor == Integer.MAX_VALUE) {
                    discardWholeCache = true;
                }
                minimumCacheableIndex = Math.max(minimumCacheableIndex, dependencyFloor);
            }

            if (!reconciliationRequired && sameSeriesState(snapshot, sinceSnapshot) && !dependenciesChanged) {
                return snapshot;
            }

            if (cache.isWriteLockedByCurrentThread()) {
                // Called recursively from calculate()/prefill on this thread while the
                // ring's write lock is held. Applying a destructive range trim here would
                // punch a hole in the cache that an in-flight iterative prefill cannot
                // refill (the prefill depth guard skips nested prefills), forcing the
                // recursive fallback to walk the gap index by index until the stack
                // overflows. Defer the trim and the observation advance to the next
                // top-level read, which reconciles against the full change journal.
                return snapshot;
            }

            boolean sourceCanRecomputeInvalidatedInput = invalidateFrom < 0
                    || (headAdvanced && !hasRecursiveDependencies())
                    || sourceLookbackIsRetained(Math.max(firstRetainedIndex, invalidateFrom), false);
            if (invalidateFrom > firstRetainedIndex && invalidateFrom <= sinceSnapshot.endIndex()
                    && hasRecursiveDependencies() && !sourceLookbackIsRetained(invalidateFrom, true)) {
                // Replaying an input below its source floor would mix a truncated
                // source window with an intact full-history recurrence prefix.
                // Only a source that reports truncation does so: a raw series or
                // raw recursive source reads retained bars directly and replays
                // consistently.
                invalidateFrom = firstRetainedIndex;
            }

            if (headAdvanced && !discardWholeCache && minimumCacheableIndex == firstRetainedIndex
                    && hasRecursiveDependencies() && snapshot.endIndex() >= sinceSnapshot.endIndex()
                    && (long) firstRetainedIndex <= (long) sinceSnapshot.endIndex() + 1
                    && sourceLookbackIsRetained(
                            snapshot.endIndex() > sinceSnapshot.endIndex() ? sinceSnapshot.endIndex() + 1
                                    : snapshot.endIndex(),
                            false)
                    && sourceCanRecomputeInvalidatedInput) {
                // Keep a consumed predecessor across a shrink or missed reads only
                // when every following input remains reconstructible. A gap that
                // already lost its first input must start a fresh recurrence.
                minimumCacheableIndex = Math.max(0, firstRetainedIndex - 1);
            }

            if (!headAdvanced && !discardWholeCache && minimumCacheableIndex == firstRetainedIndex
                    && sourceCanRecomputeInvalidatedInput) {
                // Keep the consumed predecessor only if the changed input can be
                // recomputed without its removed source lookback.
                int firstCachedIndex = cache.getFirstCachedIndex();
                if (firstCachedIndex >= 0) {
                    minimumCacheableIndex = Math.min(minimumCacheableIndex, firstCachedIndex);
                }
            }

            LastBarSync<T> lastBarSync = synchronizeLastBarCache(snapshot, invalidateFrom, minimumCacheableIndex);

            // The first-bar cache holds the indicator value for the first available
            // bar, i.e. series index firstRetainedIndex. Any published change at or
            // below that index alters the data the cached value was computed from, so
            // the cache must be cleared whenever such a change is observed - not only
            // when index 0 changes (a replaced first available bar at index
            // removedBarsCount > 0 would otherwise keep serving the stale value).
            // Dependency changes clear it as well: its value may have been computed
            // from the dependency's previous state.
            if (snapshot.removedThroughIndex() != sinceSnapshot.removedThroughIndex()
                    || (invalidateFrom >= 0 && invalidateFrom <= firstRetainedIndex) || dependenciesChanged) {
                clearFirstBarCache();
            }

            if (discardWholeCache) {
                cache.clear();
            }
            int cacheHighest = cache.synchronize(minimumCacheableIndex, snapshot.maximumBarCount(), invalidateFrom);
            if (lastBarSync.promotedIndex() >= 0 && !discardWholeCache) {
                cacheHighest = promoteFormerTerminalValue(lastBarSync, cacheHighest);
            }
            highestResultIndex = Math.max(cacheHighest, lastBarSync.lastBarIndex());

            if (!observedSeriesSnapshot.compareAndSet(sinceSnapshot, snapshot)) {
                reconciliationRequired = true;
                continue;
            }
            // The main-series snapshot is committed; a previous failed CAS no
            // longer requires reconciliation. Only dependency-observation
            // commit failures below re-enter the loop.
            reconciliationRequired = false;
            for (DependencyObservation dependencyObservation : dependencyObservations) {
                if (!dependencyObservation.commitObservation()) {
                    reconciliationRequired = true;
                }
            }
            if (reconciliationRequired) {
                continue;
            }
            return snapshot;
        }
    }

    /**
     * Observes every registered cross-series dependency against its last applied
     * snapshot, returning one observation per dependency.
     */
    private DependencyObservation[] observeDependencySeries() {
        if (observedDependencySeries.length == 0) {
            return NO_OBSERVATIONS;
        }
        DependencyObservation[] observations = new DependencyObservation[observedDependencySeries.length];
        for (int i = 0; i < observedDependencySeries.length; i++) {
            observations[i] = DependencyObservation.of(observedDependencySeries[i]);
        }
        return observations;
    }

    /**
     * Widens the invalidation window to include a dependency's changed range.
     * {@code -1} means "nothing to invalidate" on either side.
     */
    private static int unionInvalidateFrom(int backingInvalidateFrom, int dependencyInvalidateFrom) {
        if (dependencyInvalidateFrom < 0) {
            return backingInvalidateFrom;
        }
        if (backingInvalidateFrom < 0) {
            return dependencyInvalidateFrom;
        }
        return Math.min(backingInvalidateFrom, dependencyInvalidateFrom);
    }

    /**
     * A single dependency series observation: the current snapshot compared against
     * the last applied one, with the invalidation range and cache floor the
     * difference requires.
     */
    private static final class DependencyObservation {
        private final ObservedSeries observed;
        private final ObservedSeriesState state;
        private final ObservedSeriesState sinceState;
        private final boolean snapshotChanged;
        private final boolean lastBarChanged;

        static DependencyObservation of(ObservedSeries observed) {
            ObservedSeriesState since = observed.observedState.get();
            ObservedSeriesState current = ObservedSeriesState.capture(observed.series, since.snapshot().revision());
            return new DependencyObservation(observed, current, since);
        }

        private DependencyObservation(ObservedSeries observed, ObservedSeriesState state,
                ObservedSeriesState sinceState) {
            this.observed = observed;
            this.state = state;
            this.sinceState = sinceState;
            snapshotChanged = !sameSeriesState(state.snapshot(), sinceState.snapshot());
            lastBarChanged = state.lastBar() == null || sinceState.lastBar() == null
                    || !state.lastBar().isSameAs(sinceState.lastBar());
        }

        boolean changed() {
            return snapshotChanged || lastBarChanged;
        }

        /**
         * @return the lowest index in the dependency series whose cached consumer
         *         values must be dropped, or {@code -1} when the change carries no
         *         index-range invalidation (pure append)
         */
        int invalidateFrom() {
            if (!changed()) {
                return -1;
            }
            if (!snapshotChanged) {
                return state.snapshot().endIndex();
            }
            int invalidateFrom = state.snapshot().earliestChangedIndex();
            // Pure append without a journaled change index: values cached above
            // the previous end index were computed against the dependency's last
            // bar and may change now that those indexes exist.
            if (state.snapshot().endIndex() > sinceState.snapshot().endIndex()) {
                long previousEnd = sinceState.snapshot().endIndex();
                invalidateFrom = unionInvalidateFrom(invalidateFrom,
                        previousEnd >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) previousEnd + 1);
            }
            // A terminal bar mutated directly (bypassing the series journal) and
            // then displaced by an append journals no change index either: the
            // retained fingerprint no longer matches the bar, so invalidate from
            // its index rather than only the appended suffix.
            if (formerTerminalBarMutated()) {
                invalidateFrom = unionInvalidateFrom(invalidateFrom, sinceState.snapshot().endIndex());
            }
            return invalidateFrom;
        }

        private boolean formerTerminalBarMutated() {
            LastBarState sinceLastBar = sinceState.lastBar();
            return sinceLastBar != null && state.lastBar() != null && sinceLastBar.bar() != null
                    && sinceLastBar.bar() != state.lastBar().bar() && !sinceLastBar.isIntact();
        }

        /**
         * @return the lowest consumer cache index that survives the dependency change,
         *         or {@link Integer#MAX_VALUE} when nothing survives
         */
        boolean headAdvanced() {
            return state.snapshot().removedThroughIndex() != sinceState.snapshot().removedThroughIndex();
        }

        int cacheFloor() {
            if (!changed()) {
                return -1;
            }
            if (headAdvanced()) {
                // A dependency-series head advance can rebase every consumer
                // value, so no previously cached consumer result is reusable.
                return Integer.MAX_VALUE;
            }
            return state.snapshot().removedThroughIndex() + 1;
        }

        boolean commitObservation() {
            return observed.observedState.compareAndSet(sinceState, state);
        }
    }

    /**
     * Returns the lowest index whose cached value remains trustworthy after the
     * series head advanced to {@code firstRetainedIndex}: the unstable range
     * declared by {@link #getCountOfUnstableBars()} was computed from bars that no
     * longer exist and must be recomputed against the retained window.
     *
     * @param firstRetainedIndex the first series index that remains available
     * @return the cache floor for the retained range
     */
    private int unstableRangeFloor(int firstRetainedIndex) {
        final long unstableBars = getCountOfUnstableBars();
        if (unstableBars <= 0L) {
            return firstRetainedIndex;
        }
        final long floor = (long) firstRetainedIndex + unstableBars;
        return floor >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) floor;
    }

    /**
     * Reports whether values of this indicator depend, directly or through
     * recursion, on history that precedes any finite declared unstable range. Only
     * indicators with genuinely unbounded historical dependencies (for example
     * {@code AbstractEMAIndicator} or Kalman-style state filters) return
     * {@code true}; their cached values cannot be recomputed against the retained
     * window of a bounded series, so head-advance reconciliation keeps them instead
     * of applying the unstable-range floor. The default is {@code false}: a plain
     * indicator whose unstable range declares all of its lookback is invalidated
     * like any windowed indicator. {@link RecursiveCachedIndicator} overrides this
     * to {@code true}, because subclasses extend it precisely to compute each value
     * from its predecessors. Recursive subclasses over a fixed trailing window (for
     * example {@link org.ta4j.core.indicators.helpers.VolumeIndicator} or
     * {@link org.ta4j.core.indicators.statistics.PearsonCorrelationIndicator}) must
     * override it back to {@code false} so their stale bands are recomputed.
     * Classes that extend {@code CachedIndicator} directly and compute each value
     * from earlier {@code getValue} results are recursive by the same criterion and
     * must override this method to {@code true}, or the band below the unstable
     * floor is recomputed from the retained head instead of the values' original
     * history.
     *
     * @return {@code true} when values depend on earlier values beyond the declared
     *         unstable range
     */
    protected boolean hasRecursiveDependencies() {
        return false;
    }

    /**
     * Reports whether every cached value must be discarded after the series head
     * advances.
     *
     * <p>
     * Subclasses use this policy when all values are recomputable from the retained
     * window, but preserving any cached value could combine pre-advance and
     * post-advance inputs.
     *
     * @return {@code true} when no cached value survives a head advance
     */
    protected boolean requiresFullCacheInvalidationAfterHeadAdvance() {
        return false;
    }

    /**
     * Selects the cache floor applied after the series head advanced, i.e. the
     * lowest cached index that stays valid once {@code removedThroughIndex} grew.
     * Entries below the floor are evicted and recomputed against the retained
     * window on the next read; entries at or above it are kept. A subclass-retained
     * predecessor below the head also survives same-head revisions unless the
     * changed-index range invalidates it.
     *
     * <p>
     * Indicators with unbounded historical dependencies
     * ({@link #hasRecursiveDependencies()} returns {@code true}) keep every
     * retained cached value, because their results cannot be recomputed from the
     * retained window alone and the retained recurrence is still the full-history
     * value; the next appended bar continues that recurrence. Reconciliation also
     * retains the consumed predecessor in the bounded ring after a capacity-only
     * shrink or single append, provided registered sources establish that the next
     * input meets their effective cache floors. These checks traverse non-cached
     * wrappers and use each source's own retained range; advancing an unrelated
     * consumer series does not remove source lookback. Raw-series constructors do
     * not establish such a contract, and neither does a raw recursive source whose
     * series has removed bars; a raw recursive source on an unpruned series still
     * reads its whole history. An edited retained input drops that predecessor when
     * its source can no longer reconstruct the input, even if the source declares
     * no unstable bars. The whole retained window is replayed only when a
     * registered source reports lookback truncation; a raw series or raw recursive
     * source reads retained bars directly, so replaying the edited input over the
     * intact full-history prefix stays consistent. They discard their whole cache
     * only when their source graph contains a {@link CachedIndicator} that
     * explicitly requires full invalidation (a discontinuity the chain cannot
     * continue across). Numeric source floors do not invalidate unchanged values
     * that the chain has already consumed.
     * </p>
     *
     * <p>
     * All other indicators resolve one of two policies, after propagating source
     * invalidations: when the source graph - traversed through
     * {@link Indicator#getDependencies()} so non-cached wrappers are not a barrier
     * - contains a {@link CachedIndicator} that applies a floor above its own
     * default unstable-range floor (for example a rebaselining source such as
     * {@link StochasticIndicator} discarding its whole cache), this indicator
     * discards its whole cache too, because its cached values were derived from
     * source values that no longer exist. A source whose floor merely covers its
     * own declared unstable band does not trigger propagation, because that floor
     * is the band's default eviction and dependents already tolerate it. Otherwise
     * these indicators evict the declared unstable range
     * ({@code firstRetainedIndex} plus {@link #getCountOfUnstableBars()}) so that
     * re-evaluated values match a calculation against the retained window. A
     * subclass whose values are always recomputable from the retained window,
     * including any portion that only conditionally recurses (for example
     * {@link StochasticIndicator}), overrides
     * {@link #requiresFullCacheInvalidationAfterHeadAdvance()} so the whole cache
     * is discarded: keeping only the recursively derived band would preserve stale
     * results computed from evicted bars.
     * </p>
     *
     * @param firstRetainedIndex the first series index that remains available
     * @return the lowest cached index that stays valid after the head advance;
     *         {@link Integer#MAX_VALUE} discards every cached entry
     */
    protected int minimumCacheableIndexAfterHeadAdvance(int firstRetainedIndex) {
        return minimumCacheableIndexAfterHeadAdvance(firstRetainedIndex, NO_SOURCES);
    }

    /**
     * Selects the cache floor for the retained range with additional derived
     * sources treated as part of this indicator's source graph even though they are
     * not constructor-registered dependencies. Subclasses with such sources
     * override {@link #minimumCacheableIndexAfterHeadAdvance(int)} and pass them
     * here after initialization.
     *
     * @param firstRetainedIndex the first series index that remains available
     * @param derivedSources     additional sources in this indicator's source graph
     * @return the lowest cached index that stays valid after the head advance;
     *         {@link Integer#MAX_VALUE} discards every cached entry
     */
    protected final int minimumCacheableIndexAfterHeadAdvance(int firstRetainedIndex, Indicator<?>... derivedSources) {
        Set<Indicator<?>> visited = HEAD_ADVANCE_VISITED.get();
        if (visited != null) {
            return minimumCacheableIndexAfterHeadAdvance(firstRetainedIndex, derivedSources, visited);
        }
        Set<Indicator<?>> rootVisited = Collections.newSetFromMap(new IdentityHashMap<>());
        HEAD_ADVANCE_VISITED.set(rootVisited);
        try {
            return minimumCacheableIndexAfterHeadAdvance(firstRetainedIndex, derivedSources, rootVisited);
        } finally {
            HEAD_ADVANCE_VISITED.remove();
        }
    }

    /**
     * Reports whether every registered source keeps the input at {@code endIndex}
     * reconstructible from its own retained range.
     *
     * @param endIndex             the input index that must be reconstructible
     * @param undeclaredIsRetained how a graph that registers no lookback (a
     *                             raw-series constructor or a raw recursive source)
     *                             is judged: {@code false} requires positive
     *                             evidence, so a removed predecessor is never
     *                             bridged unless a raw recursive source's series
     *                             has removed no bars; {@code true} treats the
     *                             missing contract as retained, so only a source
     *                             that reports truncation fails
     * @return whether the input is reconstructible
     */
    private boolean sourceLookbackIsRetained(int endIndex, boolean undeclaredIsRetained) {
        if (sourceLookbackIndicators.length == 0) {
            // A raw-series constructor declares no lookback contract. It cannot
            // establish that a removed predecessor's next input is reconstructible,
            // but it reports no truncation either.
            return undeclaredIsRetained;
        }
        for (Indicator<?> source : sourceLookbackIndicators) {
            long sourceFloor;
            int sourceBeginIndex = source.getBarSeries().getRemovedBarsCount();
            if (source instanceof CachedIndicator<?> cached) {
                if (cached.hasRecursiveDependencies()) {
                    // Its next input must remain reconstructible too. The
                    // precomputed frontier includes recursive sources' inputs. A raw
                    // recursive source registers none, so only a series that never
                    // lost a bar proves its history is intact.
                    if (cached.sourceLookbackIndicators.length == 0 && !undeclaredIsRetained && sourceBeginIndex > 0) {
                        return false;
                    }
                    continue;
                }
                // Floors describe this source's retained range, not the consumer's.
                // An unpruned cross-series source has lost no previous-bar input.
                sourceFloor = sourceBeginIndex == 0 ? source.getCountOfUnstableBars()
                        : cached.minimumCacheableIndexAfterHeadAdvanceOf(source.getBarSeries(), sourceBeginIndex);
            } else {
                sourceFloor = (long) sourceBeginIndex + source.getCountOfUnstableBars();
            }
            if (sourceFloor == Integer.MAX_VALUE || sourceFloor > endIndex) {
                return false;
            }
        }
        return true;
    }

    private int minimumCacheableIndexAfterHeadAdvance(int firstRetainedIndex, Indicator<?>[] derivedSources,
            Set<Indicator<?>> visited) {
        if (requiresFullCacheInvalidationAfterHeadAdvance() && headAdvancedOn(getBarSeries())) {
            return Integer.MAX_VALUE;
        }
        if (hasRecursiveDependencies()) {
            // An unbounded-history chain consumed each source value while its inputs
            // were still retained, so a source that merely evicts its own lower band
            // (for example a true range losing its previous close) does not make the
            // chain stale. Only an explicit source discontinuity breaks it.
            for (Indicator<?> sourceIndicator : sourceIndicators) {
                if (sourceGraphRequiresFullCacheInvalidation(sourceIndicator, visited)) {
                    return Integer.MAX_VALUE;
                }
            }
            for (Indicator<?> derivedSource : derivedSources) {
                if (sourceGraphRequiresFullCacheInvalidation(derivedSource, visited)) {
                    return Integer.MAX_VALUE;
                }
            }
            return firstRetainedIndex;
        }
        for (Indicator<?> sourceIndicator : sourceIndicators) {
            if (sourceGraphRebaselinesBeyondDefaultBand(sourceIndicator, firstRetainedIndex, visited)) {
                return Integer.MAX_VALUE;
            }
        }
        for (Indicator<?> derivedSource : derivedSources) {
            if (sourceGraphRebaselinesBeyondDefaultBand(derivedSource, firstRetainedIndex, visited)) {
                return Integer.MAX_VALUE;
            }
        }
        return unstableRangeFloor(firstRetainedIndex);
    }

    /**
     * Whether any cached indicator in the source graph rooted at {@code source}
     * explicitly requires full invalidation after a head advance, i.e. declares a
     * discontinuity (such as a cumulative source rebaselining) that an
     * unbounded-history chain cannot continue across. Numeric floors are ignored:
     * they only re-evaluate source values the chain has already consumed. Only
     * hooks on indicators backed by the series that advanced count: a source on
     * another series did not reset.
     *
     * @param source  the source indicator to inspect
     * @param visited identity set shared with the enclosing traversal
     * @return {@code true} when an explicit full-invalidation source lies in the
     *         graph
     */
    private static boolean sourceGraphRequiresFullCacheInvalidation(Indicator<?> source, Set<Indicator<?>> visited) {
        Deque<Indicator<?>> pendingSources = new ArrayDeque<>();
        pendingSources.addLast(source);
        while (!pendingSources.isEmpty()) {
            Indicator<?> currentSource = pendingSources.removeLast();
            if (!visited.add(currentSource)) {
                continue;
            }
            if (currentSource instanceof CachedIndicator<?> cachedSource
                    && cachedSource.requiresFullCacheInvalidationAfterHeadAdvance()
                    && headAdvancedOn(cachedSource.getBarSeries())) {
                return true;
            }
            for (Indicator<?> dependency : currentSource.getDependencies()) {
                pendingSources.addLast(dependency);
            }
        }
        return false;
    }

    /**
     * Reports whether the source graph can still reconstruct the input at
     * {@code index} from retained bars. A source whose lookback floor lies above
     * the index cannot, so state built from its full-history values must not be
     * continued with truncated replacements. Subclasses that keep their own state
     * beside the cache use this to apply the same replay policy as the cache.
     *
     * @param index the input index that must be reconstructible
     * @return {@code false} only when a source reports truncation at the index
     * @since 0.30.2
     */
    protected final boolean sourceCanReconstructInputAt(int index) {
        return sourceLookbackIsRetained(index, true);
    }

    /**
     * Reports whether a head advance on {@code advancedSeries} discards every
     * cached value of this indicator, for example because its source graph holds an
     * indicator on that series that reanchors to the retained window. A reanchoring
     * source on another series does not count. Subclasses that keep their own state
     * beside the cache use this to apply the same policy.
     *
     * @param advancedSeries the series whose head advanced
     * @return {@code true} when the head advance requires a full reset
     * @since 0.30.2
     */
    protected final boolean requiresFullResetAfterHeadAdvanceOf(BarSeries advancedSeries) {
        Objects.requireNonNull(advancedSeries, "advancedSeries must not be null");
        return minimumCacheableIndexAfterHeadAdvanceOf(advancedSeries,
                advancedSeries.getRemovedBarsCount()) == Integer.MAX_VALUE;
    }

    /**
     * Selects the head-advance cache floor while {@code advancedSeries} is the
     * series whose head advance is being reconciled.
     */
    private int minimumCacheableIndexAfterHeadAdvanceOf(BarSeries advancedSeries, int firstRetainedIndex) {
        BarSeries enclosing = HEAD_ADVANCED_SERIES.get();
        HEAD_ADVANCED_SERIES.set(AbstractIndicator.unwrapBarSeries(advancedSeries));
        try {
            return minimumCacheableIndexAfterHeadAdvance(firstRetainedIndex);
        } finally {
            if (enclosing == null) {
                HEAD_ADVANCED_SERIES.remove();
            } else {
                HEAD_ADVANCED_SERIES.set(enclosing);
            }
        }
    }

    /**
     * Whether {@code series} is the series whose head advance is being reconciled,
     * or the advanced series is unknown.
     */
    private static boolean headAdvancedOn(BarSeries series) {
        BarSeries advancedSeries = HEAD_ADVANCED_SERIES.get();
        return advancedSeries == null || series != null && AbstractIndicator.unwrapBarSeries(series) == advancedSeries;
    }

    /**
     * Whether any indicator in the source graph rooted at {@code source} applies a
     * cache floor above its own default unstable-range band after the series head
     * advanced to {@code firstRetainedIndex}. Explicit full-cache policies are
     * checked before comparing saturated numeric floors, so a
     * {@link Integer#MAX_VALUE} default band cannot hide a source that requires
     * full invalidation. Every source is traversed through
     * {@link Indicator#getDependencies()}, so a rebaselining source hidden behind
     * non-cached wrappers (for example a stochastic inside a
     * {@code BinaryOperationIndicator}) still invalidates the whole cache.
     * <p>
     * The traversal is iterative and tracks visited nodes by identity, so deep
     * composition chains do not consume call-stack depth, shared subgraphs are
     * inspected once, and dependency cycles terminate.
     *
     * @param source             the source indicator to inspect
     * @param firstRetainedIndex the first series index that remains available
     * @return {@code true} when a rebaselining source lies in the graph
     */
    private static boolean sourceGraphRebaselinesBeyondDefaultBand(Indicator<?> source, int firstRetainedIndex,
            Set<Indicator<?>> visited) {
        Deque<Indicator<?>> pendingSources = new ArrayDeque<>();
        List<CachedIndicator<?>> cachedSources = new ArrayList<>();
        pendingSources.addLast(source);
        while (!pendingSources.isEmpty()) {
            Indicator<?> currentSource = pendingSources.removeLast();
            if (!visited.add(currentSource)) {
                continue;
            }
            if (currentSource instanceof CachedIndicator<?> cachedSource) {
                if (cachedSource.requiresFullCacheInvalidationAfterHeadAdvance()) {
                    return true;
                }
                cachedSources.add(cachedSource);
            }
            for (Indicator<?> dependency : currentSource.getDependencies()) {
                pendingSources.addLast(dependency);
            }
        }
        for (CachedIndicator<?> cachedSource : cachedSources) {
            int defaultBandFloor = cachedSource.unstableRangeFloor(firstRetainedIndex);
            if (cachedSource.minimumCacheableIndexAfterHeadAdvance(firstRetainedIndex) > defaultBandFloor) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the current thread holds the cache's write lock.
     *
     * <p>
     * Retained-head indicators use this to defer a destructive cache reset while a
     * recursive {@link #calculate(int)} is still in flight: resetting and
     * publishing the removal count inside the locked computation would let that
     * computation repopulate the cache with a mixed-head result, and the retry loop
     * would then observe the already-published count and reuse it. Deferring keeps
     * the observed count stale so the top-level read performs the reset once the
     * write lock is released.
     *
     * @return {@code true} if the current thread holds the cache write lock
     * @since 0.24.2
     */
    protected final boolean isCacheWriteLockedByCurrentThread() {
        return cache.isWriteLockedByCurrentThread();
    }

    private static boolean hasDeferredBarMutations(BarSeries series) {
        return series instanceof ConcurrentBarSeries concurrent && concurrent.hasDeferredBarMutations();
    }

    /**
     * Captures the backing series' terminal bar when it is being read, plus the
     * state of all registered cross-series dependencies. A shared bar can change
     * before its revision notification arrives, so outstanding deferred mutations
     * invalidate the check. The caller must then check the backing series revision
     * and retained range.
     *
     * @param index the last index read by the calculation
     * @return a check for unchanged inputs, valid for this calculation only
     * @since 0.32.1
     */
    protected final BooleanSupplier captureDependencyCheck(int index) {
        BarSeries backing = AbstractIndicator.unwrapBarSeries(getBarSeries());
        boolean terminal = index >= 0 && index == backing.getEndIndex();
        if (!terminal && observedDependencySeries.length == 0) {
            return () -> !hasDeferredBarMutations(backing);
        }
        LastBarState last = terminal ? LastBarState.capture(backing, index) : null;
        ObservedSeriesState[] before = new ObservedSeriesState[observedDependencySeries.length];
        for (int i = 0; i < before.length; i++) {
            before[i] = ObservedSeriesState.capture(observedDependencySeries[i].series, -1L);
        }
        return () -> {
            if (hasDeferredBarMutations(backing) || (terminal && (last == null || !last.isIntact()))) {
                return false;
            }
            for (int i = 0; i < before.length; i++) {
                BarSeries series = observedDependencySeries[i].series;
                if (hasDeferredBarMutations(series)) {
                    return false;
                }
                ObservedSeriesState prior = before[i];
                ObservedSeriesState current = ObservedSeriesState.capture(series, prior.snapshot().revision());
                if (!prior.unchangedThrough(index, current)) {
                    return false;
                }
            }
            return true;
        };
    }

    private static boolean sameSeriesState(BarSeriesChangeSnapshot left, BarSeriesChangeSnapshot right) {
        return left.revision() == right.revision() && left.removedThroughIndex() == right.removedThroughIndex()
                && left.maximumBarCount() == right.maximumBarCount() && left.endIndex() == right.endIndex();
    }

    private LastBarSync<T> synchronizeLastBarCache(BarSeriesChangeSnapshot snapshot, int invalidateFrom,
            int firstRetainedIndex) {
        synchronized (lastBarLock) {
            // Integer.MAX_VALUE is the head-advance sentinel meaning "discard
            // everything", never an inclusive retention floor.
            boolean discardAll = firstRetainedIndex == Integer.MAX_VALUE;
            boolean cachedIndexChangedRole = lastBarCachedIndex >= 0 && lastBarCachedIndex != snapshot.endIndex();
            boolean cachedIndexInvalid = lastBarCachedIndex >= 0
                    && (discardAll || lastBarCachedIndex < firstRetainedIndex
                            || invalidateFrom >= 0 && lastBarCachedIndex >= invalidateFrom);
            boolean computationInvalid = lastBarComputationInProgress && (discardAll
                    || lastBarComputationIndex != snapshot.endIndex() || lastBarComputationIndex < firstRetainedIndex
                    || invalidateFrom >= 0 && lastBarComputationIndex >= invalidateFrom);
            // A recursive chain reads its predecessor on the next append. When the
            // cached terminal value is still valid for its (now non-terminal) bar,
            // keep it in the main cache instead of dropping it, so the chain does not
            // have to recompute that bar, possibly after its own predecessor left the
            // retained window.
            boolean intactTerminalValue = lastBarState != null && lastBarState.isIntact();
            boolean promote = cachedIndexChangedRole && !cachedIndexInvalid && intactTerminalValue;
            promote = promote && hasRecursiveDependencies();
            int promotedIndex = promote ? lastBarCachedIndex : -1;
            T promotedValue = promote ? lastBarCachedResult : null;
            LastBarState promotedState = promote ? lastBarState : null;
            if (cachedIndexChangedRole || cachedIndexInvalid || computationInvalid) {
                clearLastBarCacheLocked();
            }
            return new LastBarSync<>(lastBarCachedIndex, promotedIndex, promotedValue, promotedState);
        }
    }

    /**
     * Publishes a former terminal value to the main cache, then checks its bar
     * again. A bar that does not publish its own mutations to the series can change
     * between the intact check and the publication; once it is no longer terminal
     * nothing fingerprints it, so the value and anything computed from it are
     * dropped instead.
     *
     * @return the highest still-cached index
     */
    private int promoteFormerTerminalValue(LastBarSync<T> lastBarSync, int cacheHighest) {
        int promotedIndex = lastBarSync.promotedIndex();
        cache.put(promotedIndex, lastBarSync.promotedValue());
        if (lastBarSync.promotedState().isIntact()) {
            return Math.max(cacheHighest, promotedIndex);
        }
        cache.invalidateFrom(promotedIndex);
        synchronized (lastBarLock) {
            clearLastBarCacheLocked();
        }
        return Math.min(cacheHighest, promotedIndex - 1);
    }

    /**
     * Result of reconciling the last-bar cache: the index it still holds (or
     * {@code -1}) and an optional former terminal value, with the bar state it was
     * computed from, to keep in the main cache.
     */
    private record LastBarSync<V>(int lastBarIndex, int promotedIndex, V promotedValue, LastBarState promotedState) {
    }

    /**
     * Gets the cached value or computes and caches it.
     *
     * @param index the series index
     * @return the indicator value
     */
    private T getOrComputeAndCache(int index) {
        return cache.getOrCompute(index, calculator, computedIndexRecorder);
    }

    /**
     * Reads an already computed value from the main cache without evaluating a
     * missing value or mapping a pruned index to the retained head.
     *
     * <p>
     * Call after {@link #synchronizeCacheWithSeries(BarSeries)} so series revisions
     * and the subclass's retention policy have been applied. Returns {@code null}
     * if a recursive calculation raced a head advance whose reconciliation is still
     * deferred. The mutable last-bar cache is not included.
     *
     * @param index the exact cached index
     * @return the cached value, or {@code null} when absent, cached as null, or
     *         awaiting head reconciliation
     * @since 0.27.1
     */
    protected final T getCachedValueOrNull(int index) {
        BarSeries series = getBarSeries();
        if (series != null && observedSeriesSnapshot.get().removedThroughIndex() != series.getRemovedBarsCount() - 1) {
            // Recursive reconciliation defers trimming while calculate holds the
            // ring lock. Entries produced during that head race are not a consumed
            // predecessor from the reconciled series state.
            return null;
        }
        return cache.get(index);
    }

    /**
     * Updates {@link #highestResultIndex} to at least {@code index} without
     * regressing under contention.
     */
    protected final void updateHighestResultIndex(int index) {
        int current;
        do {
            current = highestResultIndex;
            if (index <= current) {
                return;
            }
        } while (!HIGHEST_RESULT_INDEX_UPDATER.compareAndSet(this, current, index));
    }

    /**
     * Gets the value for indices before the removed bars count.
     *
     * <p>
     * Bars with indices &lt; {@code removedBarsCount} are no longer available in
     * the series. The series maps such accesses to the first remaining bar. Caching
     * this value must be aware of {@code removedBarsCount} changes; otherwise a
     * cached value for index 0 may become stale when the series window advances.
     *
     * <h3>Concurrency Note (TOCTOU)</h3>
     * <p>
     * This method computes the value outside the lock to avoid deadlocks with the
     * main cache lock. If the series window advances during computation (i.e.,
     * {@code removedBarsCount} changes), the computed value is returned to the
     * caller but <em>not</em> cached. This means the caller may receive a value
     * computed against bar data that is no longer the "first available" bar.
     *
     * <p>
     * In practice, this is acceptable because:
     * <ul>
     * <li>The returned value is still valid for the bar that existed at the start
     * of the request.</li>
     * <li>Subsequent calls will compute against the new first bar.</li>
     * <li>Caching stale data would be worse than returning a slightly outdated but
     * correct value.</li>
     * </ul>
     *
     * @param series           the bar series
     * @param removedBarsCount the removed bars count at the time of the request
     * @return the indicator value for the first available bar
     */
    private T getFirstBarValue(BarSeries series, int removedBarsCount) {
        if (hasRecursiveDependencies()) {
            // In a one-bar window the retained head is still terminal and its
            // consumed value has not been promoted into the main cache. Peek
            // without calculating: a missing value must still use the recursion
            // base case rather than re-enter the terminal computation.
            synchronized (lastBarLock) {
                if (lastBarCachedIndex == removedBarsCount) {
                    LastBarState state1 = LastBarState.capture(series, removedBarsCount);
                    LastBarState state2 = LastBarState.capture(series, removedBarsCount);
                    if (state1 != null && state1.isSameAs(state2) && state1.isSameAs(lastBarState)) {
                        return lastBarCachedResult;
                    }
                }
            }
            // An unbounded-history chain keeps its full-history value at the first
            // available bar; serve it rather than a re-seed from calculate(0), so
            // every request for that bar agrees. Peeking computes nothing, so
            // indicators that use calculate(0) as their recursion base case are
            // unaffected. The peek is one atomic read, so an entry evicted by a
            // concurrent head advance falls back to the base case.
            return cache.getOrElse(removedBarsCount, () -> getFirstBarBaseCaseValue(series, removedBarsCount));
        }
        return getFirstBarBaseCaseValue(series, removedBarsCount);
    }

    /**
     * Computes or serves the cached {@code calculate(0)} value for the first
     * available bar.
     */
    private T getFirstBarBaseCaseValue(BarSeries series, int removedBarsCount) {
        if (firstBarHasCachedResult && firstBarCachedRemovedBarsCount == removedBarsCount) {
            return firstBarCachedResult;
        }

        // Compute outside the lock to avoid lock-order deadlocks with the cache lock.
        T computed = calculateTracked(0);

        // If the series window advanced during computation, don't cache this value.
        if (series.getRemovedBarsCount() != removedBarsCount) {
            return computed;
        }

        synchronized (firstBarLock) {
            if (firstBarHasCachedResult && firstBarCachedRemovedBarsCount == removedBarsCount) {
                return firstBarCachedResult;
            }
            firstBarCachedRemovedBarsCount = removedBarsCount;
            firstBarCachedResult = computed;
            firstBarHasCachedResult = true;
            return computed;
        }
    }

    /**
     * Gets the value for the last bar with mutation-aware caching.
     *
     * <p>
     * The last bar (endIndex) is special because it may be mutated (e.g., via
     * {@link Bar#addTrade(Num, Num)} or {@link Bar#addPrice(Num)}), or replaced via
     * {@link BarSeries#addBar(Bar, boolean)} with {@code replace=true}. This method
     * caches the result but invalidates it if the bar has been modified since the
     * last computation (tracked via trades count and close price). The computation
     * is performed outside the lock to avoid lock-order deadlocks with the main
     * cache.
     *
     * @param index  the series index (should be endIndex)
     * @param series the bar series
     * @return the indicator value
     */
    private T getLastBarValue(int index, BarSeries series) {
        LastBarState snapshotState;
        long snapshotInvalidationCount;

        boolean ownsComputation = false;
        boolean timedOut = false;
        while (true) {
            synchronized (lastBarLock) {
                LastBarState state1 = LastBarState.capture(series, index);
                LastBarState state2 = LastBarState.capture(series, index);

                boolean stableRead = state1 != null && state1.isSameAs(state2);
                LastBarState currentState = stableRead ? state1 : null;

                if (stableRead && index == lastBarCachedIndex && currentState.isSameAs(lastBarState)) {
                    return lastBarCachedResult;
                }

                // Check write lock BEFORE lastBarComputationInProgress to handle recursive
                // calls from calculate() while holding the cache write lock. In this case,
                // we must bypass caching to avoid advancing highestResultIndex while the
                // main cache doesn't have the value stored.
                if (cache.isWriteLockedByCurrentThread()) {
                    snapshotState = currentState;
                    snapshotInvalidationCount = -1;
                    break;
                }

                if (!lastBarComputationInProgress) {
                    lastBarComputationInProgress = true;
                    lastBarComputationIndex = index;
                    ownsComputation = true;
                    snapshotState = currentState;
                    snapshotInvalidationCount = lastBarCacheInvalidationCount;
                    break;
                }

                // If we already timed out waiting for another computation, compute
                // independently to prevent indefinite blocking
                if (timedOut) {
                    snapshotState = currentState;
                    snapshotInvalidationCount = -1;
                    break;
                }

                try {
                    // Wait with timeout to prevent indefinite hangs if the owning thread
                    // dies or encounters an unexpected issue. After timeout, we compute
                    // independently rather than blocking forever.
                    lastBarLock.wait(lastBarWaitTimeoutMs);
                    // Only mark as timed out if the computation is still in progress.
                    // If notifyAll() woke us because computation finished, we should
                    // loop back and re-check for a cache hit (or become the new owner).
                    if (lastBarComputationInProgress) {
                        timedOut = true;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    snapshotState = currentState;
                    snapshotInvalidationCount = -1;
                    break;
                }
            }
        }

        final T computed;
        try {
            computed = calculateTracked(index);
        } catch (RuntimeException | Error error) {
            if (ownsComputation) {
                synchronized (lastBarLock) {
                    lastBarComputationInProgress = false;
                    lastBarComputationIndex = -1;
                    lastBarLock.notifyAll();
                }
            }
            throw error;
        }

        if (!ownsComputation) {
            // snapshotInvalidationCount == -1 signals that caching should be skipped
            // (e.g., recursive call while holding cache write lock, or thread
            // interrupted). In these cases, do not update highestResultIndex to avoid
            // creating a stale state where the index tracker is ahead of actual cached
            // values.
            if (snapshotInvalidationCount != -1) {
                updateHighestResultIndex(index);
            }
            return computed;
        }

        synchronized (lastBarLock) {
            try {
                if (snapshotInvalidationCount == lastBarCacheInvalidationCount) {
                    LastBarState state1 = LastBarState.capture(series, index);
                    LastBarState state2 = LastBarState.capture(series, index);

                    boolean stableRead = state1 != null && state1.isSameAs(state2);

                    if (stableRead && state1.isSameAs(snapshotState)) {
                        lastBarState = snapshotState;
                        lastBarCachedResult = computed;
                        lastBarCachedIndex = index;
                        updateHighestResultIndex(index);
                    }
                } else {
                    // Cache was invalidated while this computation was in flight.
                    // Return the computed value to the caller, but do not update any
                    // cache state (including highestResultIndex) to avoid resurrecting
                    // invalidated state.
                }
                return computed;
            } finally {
                lastBarComputationInProgress = false;
                lastBarComputationIndex = -1;
                lastBarLock.notifyAll();
            }
        }
    }

    /**
     * Clears all cached values for this indicator.
     * <p>
     * Intended for indicators whose outputs can change retroactively (e.g., rolling
     * window recomputations). Regular indicators should not need to call this, as
     * cached values are assumed stable.
     */
    protected void invalidateCache() {
        clearLastBarCache();
        clearFirstBarCache();
        cache.clear();
        highestResultIndex = -1;
    }

    /**
     * Clears this cache and the registered cached source graph after an owner has
     * detected a retained-value change that the series cannot publish. Clearing
     * only the enclosing cache would allow its replay to consume stale source
     * values. Shared nodes and cycles are visited once, without evaluating sources.
     *
     * <p>
     * Call outside the series read scope and any owner monitor acquired by cache
     * calculations. The caller owns resetting its additional recursive state and
     * verifying that the history remains stable across the subsequent replay.
     *
     * @since 0.25.1
     */
    protected final void invalidateCacheIncludingDependencies() {
        Set<Indicator<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Indicator<?>> pending = new ArrayDeque<>();
        pending.add(this);
        while (!pending.isEmpty()) {
            Indicator<?> indicator = pending.removeLast();
            if (!visited.add(indicator)) {
                continue;
            }
            if (indicator instanceof CachedIndicator<?> cached) {
                cached.invalidateCache();
            }
            pending.addAll(indicator.getDependencies());
        }
    }

    /**
     * Clears cached values from the specified index (inclusive) to the end of the
     * cache. Values before the index remain cached.
     *
     * <p>
     * If an affected last-bar computation is in progress, its result will not be
     * cached.
     *
     * @param index the first index to invalidate; if negative, the entire cache is
     *              cleared
     */
    protected void invalidateFrom(int index) {
        int lastBarIndex;
        synchronized (lastBarLock) {
            lastBarIndex = lastBarCachedIndex;
            if (lastBarIndex >= index || (lastBarComputationInProgress && lastBarComputationIndex >= index)) {
                clearLastBarCacheLocked();
                lastBarIndex = -1;
            }
        }

        if (index <= 0) {
            clearFirstBarCache();
        }

        cache.invalidateFrom(index);
        int cacheHighest = cache.getHighestResultIndex();

        // Preserve last-bar cache knowledge when it is still valid. This avoids
        // decreasing highestResultIndex when the primary cache does not contain the
        // last-bar result.
        highestResultIndex = Math.max(cacheHighest, lastBarIndex);
    }

    /**
     * Clears the last-bar cache state.
     */
    private void clearLastBarCache() {
        synchronized (lastBarLock) {
            clearLastBarCacheLocked();
        }
    }

    private void clearLastBarCacheLocked() {
        lastBarCacheInvalidationCount++;
        lastBarState = null;
        lastBarCachedResult = null;
        lastBarCachedIndex = -1;
    }

    private void clearFirstBarCache() {
        synchronized (firstBarLock) {
            firstBarCachedRemovedBarsCount = -1;
            firstBarHasCachedResult = false;
            firstBarCachedResult = null;
        }
    }

    /**
     * Marks the value being calculated on this thread as transient: it is returned
     * to the caller but neither this indicator nor any cached indicator computing
     * from it stores it, so a later read recomputes.
     *
     * <p>
     * Call from {@link #calculate(int)} when the result is undefined only because
     * of a condition a retry could clear, such as history that kept changing during
     * the calculation or a source that failed once. Deterministic undefined results
     * must not be marked: they are final answers and belong in the cache.
     *
     * @since 0.29.1
     */
    protected static void markResultTransient() {
        TransientScope scope = TRANSIENT_SCOPE.get();
        // Outside an evaluation the mark would leak into the next one.
        if (scope.depth > 0) {
            scope.tainted = true;
        }
    }

    /**
     * Whether the calculation running on this thread has read a transient value
     * (see {@link #markResultTransient()}).
     *
     * <p>
     * Indicators that keep state besides this cache, such as running sums or scan
     * frontiers, must not commit it while this returns {@code true}: the value they
     * would commit is not a final answer. A spurious {@code true} only costs a
     * recomputation.
     *
     * @return {@code true} when a transient value was read during this calculation
     * @since 0.29.1
     */
    protected static boolean isResultTransient() {
        return TRANSIENT_SCOPE.get().tainted;
    }

    /**
     * Performs {@code read} and returns its result, or throws when the read
     * produced a value marked with {@link #markResultTransient()}.
     *
     * <p>
     * Use when a result is committed to state other than this cache, such as an
     * incremental scan frontier or an analysis snapshot, so a transient value is
     * never recorded there and the caller can retry instead.
     *
     * @param read  the read to perform, typically a source indicator lookup
     * @param index the bar index passed to {@code read}
     * @param <V>   the value type
     * @return the value read
     * @throws TransientValueException when the value read was transient
     * @since 0.29.1 (public since 0.30.2)
     */
    public static <V> V readNonTransient(IntFunction<V> read, int index) {
        TransientScope scope = enterTransientScope();
        boolean outerTainted = scope.tainted;
        scope.tainted = false;
        V value;
        boolean tainted;
        try {
            value = read.apply(index);
        } finally {
            tainted = scope.tainted;
            scope.tainted = outerTainted || tainted;
            exitTransientScope(scope);
        }
        if (tainted) {
            throw new TransientValueException(index);
        }
        return value;
    }

    /**
     * Thrown by {@link #readNonTransient(IntFunction, int)} when the value read was
     * transient. A later read at the same index may succeed.
     *
     * @since 0.29.1
     */
    public static final class TransientValueException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        TransientValueException(int index) {
            super("transient value at index " + index);
        }
    }

    private static final ThreadLocal<TransientScope> TRANSIENT_SCOPE = ThreadLocal.withInitial(TransientScope::new);

    /**
     * Per-thread state for one top-level evaluation. Transient values are kept in
     * {@code values} until the evaluation ends so a recursive indicator reads its
     * transient predecessor instead of recomputing the whole chain.
     */
    static final class TransientScope {
        private int depth;
        boolean tainted;
        private boolean retriesExhausted;
        private Map<CachedIndicator<?>, Map<Integer, Object>> values;
        // Entries in creation order; depths never decrease along the list because
        // deeper entries are dropped when their read returns. Dropping by depth
        // rather than at depth zero keeps a frame lost to a StackOverflowError
        // from pinning stale values on this thread.
        private final ArrayList<TransientEntry> entries = new ArrayList<>();

        private Map<Integer, Object> valuesOf(CachedIndicator<?> indicator) {
            return values == null ? null : values.get(indicator);
        }

        private void put(CachedIndicator<?> indicator, int index, Object value) {
            if (values == null) {
                values = new IdentityHashMap<>();
            }
            values.computeIfAbsent(indicator, ignored -> new HashMap<>()).put(index, value);
            entries.add(new TransientEntry(indicator, index, depth));
        }

        private void dropDeeperThan(int keptDepth) {
            for (int i = entries.size() - 1; i >= 0 && entries.get(i).depth() > keptDepth; i--) {
                TransientEntry entry = entries.remove(i);
                Map<Integer, Object> indicatorValues = values.get(entry.indicator());
                indicatorValues.remove(entry.index());
                if (indicatorValues.isEmpty()) {
                    values.remove(entry.indicator());
                }
            }
        }
    }

    private record TransientEntry(CachedIndicator<?> indicator, int index, int depth) {
    }

    /**
     * Carries a transient value past the cache stores of the indicator that
     * computed it. Never escapes that indicator's {@link #getValue(int)}.
     */
    static final class TransientResult extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        final transient Object value;
        final int index;

        TransientResult(Object value, int index) {
            super(null, null, false, false);
            this.value = value;
            this.index = index;
        }
    }

    static TransientScope enterTransientScope() {
        TransientScope scope = TRANSIENT_SCOPE.get();
        if (scope.depth == 0) {
            scope.retriesExhausted = false;
        }
        scope.depth++;
        return scope;
    }

    static void exitTransientScope(TransientScope scope) {
        int depth = --scope.depth;
        if (!scope.entries.isEmpty()) {
            scope.dropDeeperThan(depth);
        }
        if (depth <= 0) {
            scope.depth = 0;
            scope.tainted = false;
        }
    }

    final T calculateTracked(int index) {
        TransientScope scope = TRANSIENT_SCOPE.get();
        Map<Integer, Object> transientValues = scope.valuesOf(this);
        if (transientValues != null && transientValues.containsKey(index)) {
            scope.tainted = true;
            throw new TransientResult(transientValues.get(index), index);
        }
        boolean outerTainted = scope.tainted;
        scope.tainted = false;
        T value;
        boolean tainted;
        try {
            value = calculate(index);
        } finally {
            tainted = scope.tainted;
            scope.tainted = outerTainted || tainted;
        }
        if (!tainted) {
            return value;
        }
        scope.put(this, index, value);
        throw new TransientResult(value, index);
    }

    /**
     * Returns the underlying cache buffer.
     * <p>
     * For internal use by subclasses (e.g., RecursiveCachedIndicator).
     *
     * @return the cache buffer
     */
    CachedBuffer<T> getCache() {
        return cache;
    }

    /**
     * Checks whether the specified index is already computed and cached.
     *
     * @param index the bar index
     * @return true if the index is cached, false otherwise
     */
    protected boolean isCached(int index) {
        return cache.isCached(index);
    }
}
