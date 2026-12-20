/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.ta4j.core.num.Num;

/**
 * Base implementation of a {@link Bar}.
 */
public class BaseBar implements Bar {
    private static final long serialVersionUID = 8038383777467488147L;

    private static final ThreadLocal<MutationState> MUTATION_STATE = new ThreadLocal<>();
    private static final ConcurrentBarSeries[] NO_WRITE_LEASES = new ConcurrentBarSeries[0];
    private static final Comparator<ConcurrentBarSeries> LEASE_ORDER = Comparator
            .comparingLong(ConcurrentBarSeries::retainedMutationLockOrder);

    /**
     * Weak retaining-series registrations. The common single-owner case keeps only
     * one weak registration; a map is promoted lazily when a bar is shared by
     * multiple series. Registrations of a shared bar are enqueued on the shared
     * {@link RegistrationReclaimer} queue when their series is collected, so the
     * bar is compacted back even if it is never attached, detached or mutated
     * again.
     */
    private transient RetainingSeriesRegistration retainingSeriesOwner;
    private transient Map<RetainingSeriesRegistration, RetainingSeriesRegistration> retainingSeries;
    /**
     * Weak reference to this bar shared by the registrations of
     * {@link #retainingSeries}, through which the reclaimer finds the bar of a
     * cleared registration; {@code null} while the bar is not shared.
     */
    private transient WeakReference<BaseBar> retainingBarReference;

    private record RetainedSeriesMutation(BaseBarSeries series, int index) {
    }

    static final class RetainedBarMutationPublication {

        private final BaseBar bar;
        private final List<RetainedSeriesMutation> mutations;
        private final int publicationCount;
        private final Throwable failure;
        private final List<RetainedBarMutationPublication> nestedPublications;

        private RetainedBarMutationPublication(final BaseBar bar, final List<RetainedSeriesMutation> mutations,
                final int publicationCount, final Throwable failure) {
            this(bar, mutations, publicationCount, failure, List.of());
        }

        private RetainedBarMutationPublication(final BaseBar bar, final List<RetainedSeriesMutation> mutations,
                final int publicationCount, final Throwable failure,
                final List<RetainedBarMutationPublication> nestedPublications) {
            this.bar = bar;
            this.mutations = mutations;
            this.publicationCount = publicationCount;
            this.failure = failure;
            this.nestedPublications = List.copyOf(nestedPublications);
        }

        private static RetainedBarMutationPublication combine(final RetainedBarMutationPublication primary,
                final List<RetainedBarMutationPublication> nestedPublications) {
            if (nestedPublications.isEmpty()) {
                return primary;
            }
            if (primary == null) {
                return new RetainedBarMutationPublication(null, List.of(), 0, null, nestedPublications);
            }
            return new RetainedBarMutationPublication(primary.bar, primary.mutations, primary.publicationCount,
                    primary.failure, nestedPublications);
        }

        void publish() {
            Throwable publicationFailure = mergeFailures(this.failure, publishCallbacks());
            for (RetainedBarMutationPublication nestedPublication : nestedPublications) {
                try {
                    nestedPublication.publish();
                } catch (RuntimeException | Error cause) {
                    publicationFailure = mergeFailures(publicationFailure, cause);
                }
            }
            if (publicationFailure instanceof RuntimeException exception) {
                throw exception;
            }
            if (publicationFailure instanceof Error error) {
                throw error;
            }
        }

        private Throwable publishCallbacks() {
            Throwable publicationFailure = null;
            for (int publication = 0; publication < publicationCount; publication++) {
                for (RetainedSeriesMutation mutation : mutations) {
                    try {
                        mutation.series().retainedBarMutated(bar, mutation.index());
                    } catch (RuntimeException | Error cause) {
                        publicationFailure = mergeFailures(publicationFailure, cause);
                    }
                }
            }
            return publicationFailure;
        }

        private static Throwable mergeFailures(final Throwable first, final Throwable second) {
            if (first == null) {
                return second;
            }
            if (second == null) {
                return first;
            }
            if (first != second) {
                first.addSuppressed(second);
            }
            return first;
        }
    }

    /**
     * Thread-local scope of a bar mutation. A scope that defers nested publication
     * collects the publications of every other bar the mutation changes, so they
     * run only after the mutating thread has released the write leases it holds.
     */
    static final class MutationState {

        private final BaseBar bar;
        private final MutationState nestedPublicationSink;
        private final ConcurrentBarSeries[] leases;
        private List<RetainedBarMutationPublication> nestedPublications;
        private int suppressionDepth;
        private int publicationCount;

        private MutationState(final BaseBar bar, final boolean defersNestedPublication) {
            this.bar = bar;
            this.nestedPublicationSink = defersNestedPublication ? this : null;
            this.leases = NO_WRITE_LEASES;
        }

        private MutationState(final BaseBar bar, final ConcurrentBarSeries[] leases) {
            this.bar = bar;
            this.nestedPublicationSink = this;
            this.leases = leases;
        }

        private MutationState(final BaseBar bar, final MutationState enclosingState) {
            this.bar = bar;
            this.nestedPublicationSink = enclosingState == null ? null : enclosingState.nestedPublicationSink;
            this.leases = NO_WRITE_LEASES;
        }

        private boolean defersNestedPublication() {
            return nestedPublicationSink != null;
        }

        /**
         * @return the series whose write locks the mutation collecting nested
         *         publications holds; they may publish while it runs
         */
        private ConcurrentBarSeries[] nestedPublicationLeases() {
            return nestedPublicationSink.leases;
        }

        private void deferNestedPublication(final RetainedBarMutationPublication publication) {
            if (nestedPublicationSink != this) {
                nestedPublicationSink.deferNestedPublication(publication);
                return;
            }
            if (nestedPublications == null) {
                nestedPublications = new ArrayList<>();
            }
            nestedPublications.add(publication);
        }

        private List<RetainedBarMutationPublication> nestedPublications() {
            return nestedPublications == null ? List.of() : nestedPublications;
        }
    }

    /**
     * A weak identity registration stores one series and all of its retained
     * indexes. Shared bars use registrations as both weak map keys and values,
     * avoiding a separate identity-key allocation.
     */
    private static class RetainingSeriesRegistration extends WeakReference<BaseBarSeries> {

        private final int identityHash;
        private int firstIndex;
        private NavigableMap<Integer, Boolean> additionalIndexes;

        private RetainingSeriesRegistration(final BaseBarSeries series, final int index) {
            this(series, index, null);
        }

        private RetainingSeriesRegistration(final BaseBarSeries series, final int index,
                final ReferenceQueue<BaseBarSeries> queue) {
            super(series, queue);
            this.identityHash = System.identityHashCode(series);
            this.firstIndex = index;
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(final Object other) {
            if (other == this) {
                return true;
            }
            if (!(other instanceof RetainingSeriesRegistration registration)) {
                return false;
            }
            final BaseBarSeries series = get();
            return series != null && series == registration.get();
        }

        private void attach(final int index) {
            if (index < firstIndex) {
                indexes().put(firstIndex, Boolean.TRUE);
                firstIndex = index;
            } else if (index > firstIndex) {
                indexes().put(index, Boolean.TRUE);
            }
        }

        private boolean detach(final int index) {
            if (index != firstIndex) {
                if (additionalIndexes != null) {
                    additionalIndexes.remove(index);
                }
                return true;
            }
            if (additionalIndexes == null || additionalIndexes.isEmpty()) {
                return false;
            }
            firstIndex = additionalIndexes.firstKey();
            additionalIndexes.pollFirstEntry();
            return true;
        }

        private int firstIndex() {
            return firstIndex;
        }

        private NavigableMap<Integer, Boolean> indexes() {
            if (additionalIndexes == null) {
                additionalIndexes = new TreeMap<>();
            }
            return additionalIndexes;
        }
    }

    /**
     * Registration of a bar retained by several series. Only these are enqueued on
     * the reclaimer queue and carry the bar, so the single-owner registration of
     * every unshared bar stays as small as before.
     */
    @SuppressFBWarnings(value = "EQ_DOESNT_OVERRIDE_EQUALS", justification = "A registration is identified by its series alone; the bar reference only lets the reclaimer find the bar.")
    private static final class SharedRetainingSeriesRegistration extends RetainingSeriesRegistration {

        /**
         * The bar (weak, so a pending queue entry never keeps the bar alive).
         */
        private final WeakReference<BaseBar> bar;

        private SharedRetainingSeriesRegistration(final BaseBarSeries series, final int index,
                final WeakReference<BaseBar> bar) {
            super(series, index, RegistrationReclaimer.queue());
            this.bar = bar;
        }
    }

    /**
     * Compacts shared bars whose retaining series were collected. One daemon
     * thread, started with the first shared bar, waits on the queue of all shared
     * registrations, so a bar returns to the single-owner registration even if it
     * is never used again; nothing runs on the read path.
     *
     * <p>
     * The thread runs for the rest of the JVM's life unless it is interrupted: an
     * entry can arrive at any time after the last shared bar was created, so it
     * cannot stop when idle. In a redeployable class loader it therefore keeps
     * ta4j's loader reachable after undeploy, like other library threads; a JVM
     * that never shares a bar between series never starts it. After an interrupt,
     * or if it could not be started, shared bars are still compacted when a series
     * attaches or detaches them.
     */
    private static final class RegistrationReclaimer {
        private static final Logger LOG = LoggerFactory.getLogger(RegistrationReclaimer.class);
        /**
         * The queue of all shared registrations, or {@code null} if the thread could
         * not be started: registrations are then not enqueued (nothing would drain
         * them) and a shared bar is compacted when it is attached or detached again.
         */
        private static final ReferenceQueue<BaseBarSeries> QUEUE = startReclaimer();
        /** Cleared when the thread ends, so no entry is queued that nothing drains. */
        private static volatile boolean running = QUEUE != null;

        private RegistrationReclaimer() {
        }

        /**
         * @return the queue for a new shared registration, or {@code null} while no
         *         reclaimer drains it
         */
        private static ReferenceQueue<BaseBarSeries> queue() {
            return running ? QUEUE : null;
        }

        private static ReferenceQueue<BaseBarSeries> startReclaimer() {
            final ReferenceQueue<BaseBarSeries> queue = new ReferenceQueue<>();
            try {
                // no inherited thread locals: they would stay reachable for the JVM's life
                final Thread thread = new Thread(null, () -> run(queue), "ta4j-retained-bar-reclaimer", 0, false);
                thread.setDaemon(true);
                // no context class loader, so the thread does not pin an application's loader
                thread.setContextClassLoader(null);
                thread.start();
                return queue;
            } catch (RuntimeException | OutOfMemoryError e) {
                // for example a container thread limit: sharing bars must keep working
                LOG.warn("Could not start the retained-bar reclaimer; shared bars are compacted when they are"
                        + " attached or detached", e);
                return null;
            }
        }

        private static void run(final ReferenceQueue<BaseBarSeries> queue) {
            while (true) {
                try {
                    if (queue.remove() instanceof SharedRetainingSeriesRegistration registration) {
                        final BaseBar bar = registration.bar.get();
                        if (bar != null) {
                            bar.reclaimRetainingSeries(registration);
                        }
                    }
                } catch (InterruptedException e) {
                    // only an explicit interrupt stops the thread; entries already queued stay
                    // until their bar is attached or detached again
                    running = false;
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException e) {
                    // the only reclaimer: keep draining the queue
                    LOG.warn("Could not compact a retained bar registration", e);
                }
            }
        }
    }

    /** The time period (e.g. 1 day, 15 min, etc.) of the bar. */
    private final Duration timePeriod;

    /** The begin time of the bar period (in UTC). */
    private final Instant beginTime;

    /** The end time of the bar period (in UTC). */
    private final Instant endTime;

    /** The open price of the bar period. */
    private Num openPrice;

    /** The high price of the bar period. */
    private Num highPrice;

    /** The low price of the bar period. */
    private Num lowPrice;

    /** The close price of the bar period. */
    private Num closePrice;

    /** The total traded volume of the bar period. */
    private Num volume;

    /** The total traded amount of the bar period. */
    private Num amount;

    /** The number of trades of the bar period. */
    private long trades;

    /**
     * Constructor.
     *
     * <ul>
     * <li>If {@link #timePeriod} is not provided, it will be calculated as
     * {@link #endTime} - {@link #beginTime}.
     * <li>If {@link #beginTime} is not provided, it will be calculated as
     * {@link #endTime} - {@link #timePeriod}.
     * <li>If {@link #endTime} is not provided, it will be calculated as
     * {@link #beginTime} + {@link #timePeriod}.
     * </ul>
     *
     * @param timePeriod the time period (optional if beginTime and endTime is
     *                   given)
     * @param beginTime  the begin time of the bar period (in UTC) (optional if
     *                   endTime is given)
     * @param endTime    the end time of the bar period (in UTC) (optional if
     *                   beginTime is given)
     * @param openPrice  the open price of the bar period
     * @param highPrice  the highest price of the bar period
     * @param lowPrice   the lowest price of the bar period
     * @param closePrice the close price of the bar period
     * @param volume     the total traded volume of the bar period
     * @param amount     the total traded amount of the bar period
     * @param trades     the number of trades of the bar period
     * @throws NullPointerException     if given or calculated {@link #timePeriod},
     *                                  {@link #beginTime} or {@link #endTime}
     *                                  values are {@code null}
     * @throws IllegalArgumentException if the calculated timePeriod between the
     *                                  provided beginTime and endTime does not
     *                                  match the provided timePeriod, if the high
     *                                  price is below the low price, the open
     *                                  price, or the close price, if the low price
     *                                  is above the open price or the close price,
     *                                  if volume or amount is negative, or if the
     *                                  number of trades is negative
     */
    public BaseBar(Duration timePeriod, Instant beginTime, Instant endTime, Num openPrice, Num highPrice, Num lowPrice,
            Num closePrice, Num volume, Num amount, long trades) {
        this(BarValues.of(timePeriod, beginTime, endTime, openPrice, highPrice, lowPrice, closePrice, volume, amount,
                trades));
    }

    private BaseBar(BarValues values) {
        this.timePeriod = values.timePeriod();
        this.beginTime = values.beginTime();
        this.endTime = values.endTime();
        this.openPrice = values.openPrice();
        this.highPrice = values.highPrice();
        this.lowPrice = values.lowPrice();
        this.closePrice = values.closePrice();
        this.volume = values.volume();
        this.amount = values.amount();
        this.trades = values.trades();
    }

    /**
     * Validates the OHLC invariant: for every non-null price pair, the high price
     * must be greater than or equal to both the open and the close price, and the
     * low price must be less than or equal to both the open and the close price.
     *
     * @param openPrice  the open price, may be {@code null}
     * @param highPrice  the high price, may be {@code null}
     * @param lowPrice   the low price, may be {@code null}
     * @param closePrice the close price, may be {@code null}
     * @throws IllegalArgumentException if the OHLC invariant is violated
     */
    private static void validatePrices(Num openPrice, Num highPrice, Num lowPrice, Num closePrice) {
        if (highPrice != null && lowPrice != null && highPrice.isLessThan(lowPrice)) {
            throw new IllegalArgumentException(
                    "High price must be greater than or equal to low price, but was " + highPrice + " < " + lowPrice);
        }
        if (highPrice != null && openPrice != null && highPrice.isLessThan(openPrice)) {
            throw new IllegalArgumentException(
                    "High price must be greater than or equal to open price, but was " + highPrice + " < " + openPrice);
        }
        if (highPrice != null && closePrice != null && highPrice.isLessThan(closePrice)) {
            throw new IllegalArgumentException("High price must be greater than or equal to close price, but was "
                    + highPrice + " < " + closePrice);
        }
        if (lowPrice != null && openPrice != null && lowPrice.isGreaterThan(openPrice)) {
            throw new IllegalArgumentException(
                    "Low price must be less than or equal to open price, but was " + lowPrice + " > " + openPrice);
        }
        if (lowPrice != null && closePrice != null && lowPrice.isGreaterThan(closePrice)) {
            throw new IllegalArgumentException(
                    "Low price must be less than or equal to close price, but was " + lowPrice + " > " + closePrice);
        }
    }

    /**
     * Validated constructor input. {@link #of} resolves the time span and the
     * canonical constructor enforces the price, volume, amount and trade
     * invariants, so an invalid bar is rejected while the arguments of
     * {@code this(...)} are evaluated, before any {@code BaseBar} instance exists.
     * A failed construction therefore never leaves a partially initialized bar for
     * a subclass (or its finalizer) to observe.
     */
    private record BarValues(Duration timePeriod, Instant beginTime, Instant endTime, Num openPrice, Num highPrice,
            Num lowPrice, Num closePrice, Num volume, Num amount, long trades) {

        BarValues {
            validatePrices(openPrice, highPrice, lowPrice, closePrice);
            if (volume != null && volume.isNegative()) {
                throw new IllegalArgumentException("Volume cannot be negative, but was " + volume);
            }
            if (amount != null && amount.isNegative()) {
                throw new IllegalArgumentException("Amount cannot be negative, but was " + amount);
            }
            if (trades < 0) {
                throw new IllegalArgumentException("Number of trades cannot be negative, but was " + trades);
            }
        }

        static BarValues of(Duration timePeriod, Instant beginTime, Instant endTime, Num openPrice, Num highPrice,
                Num lowPrice, Num closePrice, Num volume, Num amount, long trades) {
            final Duration resolvedTimePeriod;
            if (timePeriod != null) {
                if (beginTime != null && endTime != null
                        && timePeriod.compareTo(Duration.between(beginTime, endTime)) != 0) {
                    throw new IllegalArgumentException(
                            "The calculated timePeriod between beginTime and endTime does not match the given timePeriod.");
                }
                resolvedTimePeriod = timePeriod;
            } else if (beginTime != null && endTime != null) {
                resolvedTimePeriod = Duration.between(beginTime, endTime);
            } else {
                throw new NullPointerException("Time period cannot be null");
            }

            final Instant resolvedBeginTime;
            if (beginTime == null && endTime != null) {
                resolvedBeginTime = endTime.minus(resolvedTimePeriod);
            } else if (beginTime != null) {
                resolvedBeginTime = beginTime;
            } else {
                throw new NullPointerException("Begin time cannot be null");
            }

            final Instant resolvedEndTime;
            if (beginTime != null && endTime == null) {
                resolvedEndTime = beginTime.plus(resolvedTimePeriod);
            } else if (endTime != null) {
                resolvedEndTime = endTime;
            } else {
                throw new NullPointerException("End time cannot be null");
            }

            return new BarValues(resolvedTimePeriod, resolvedBeginTime, resolvedEndTime, openPrice, highPrice, lowPrice,
                    closePrice, volume, amount, trades);
        }
    }

    void attachToBarSeries(final BaseBarSeries series, final int index) {
        synchronized (this) {
            purgeClearedRetainingSeries();
            if (retainingSeries != null) {
                final RetainingSeriesRegistration registration = findRetainingSeries(series);
                if (registration != null) {
                    registration.attach(index);
                } else {
                    final RetainingSeriesRegistration newRegistration = new SharedRetainingSeriesRegistration(series,
                            index, retainingBarReference);
                    retainingSeries.put(newRegistration, newRegistration);
                }
                return;
            }
            final RetainingSeriesRegistration ownerRegistration = retainingSeriesOwner;
            final BaseBarSeries owner = ownerRegistration == null ? null : ownerRegistration.get();
            if (owner == null) {
                retainingSeriesOwner = new RetainingSeriesRegistration(series, index);
            } else if (owner == series) {
                ownerRegistration.attach(index);
            } else {
                promoteRetainingSeries(owner, ownerRegistration, series, index);
            }
        }
    }

    void detachFromBarSeries(final BaseBarSeries series, final int index) {
        synchronized (this) {
            purgeClearedRetainingSeries();
            if (retainingSeries != null) {
                final RetainingSeriesRegistration registration = findRetainingSeries(series);
                if (registration != null && !registration.detach(index)) {
                    retainingSeries.remove(registration);
                }
                compactRetainingSeries();
            } else if (retainingSeriesOwner != null && retainingSeriesOwner.get() == series
                    && !retainingSeriesOwner.detach(index)) {
                retainingSeriesOwner = null;
            }
        }
    }

    private void promoteRetainingSeries(final BaseBarSeries owner, final RetainingSeriesRegistration ownerRegistration,
            final BaseBarSeries series, final int index) {
        final WeakReference<BaseBar> barReference = new WeakReference<>(this);
        final Map<RetainingSeriesRegistration, RetainingSeriesRegistration> registrations = new HashMap<>(4);
        final RetainingSeriesRegistration existing = new SharedRetainingSeriesRegistration(owner,
                ownerRegistration.firstIndex(), barReference);
        existing.additionalIndexes = ownerRegistration.additionalIndexes;
        registrations.put(existing, existing);
        final RetainingSeriesRegistration added = new SharedRetainingSeriesRegistration(series, index, barReference);
        registrations.put(added, added);
        retainingSeriesOwner = null;
        retainingBarReference = barReference;
        retainingSeries = registrations;
    }

    private RetainingSeriesRegistration findRetainingSeries(final BaseBarSeries series) {
        for (final RetainingSeriesRegistration registration : retainingSeries.keySet()) {
            if (registration.get() == series) {
                return registration;
            }
        }
        return null;
    }

    /**
     * @return whether more than one series retains this bar, i.e. it keeps the
     *         shared registrations
     */
    boolean isRetainedBySeveralSeries() {
        synchronized (this) {
            return retainingSeries != null;
        }
    }

    /**
     * @return the shared registrations of this bar (empty while one series retains
     *         it); tests simulate the collection of a series with
     *         {@link Reference#enqueue()}
     */
    List<Reference<BaseBarSeries>> sharedRetainingSeriesRegistrations() {
        synchronized (this) {
            return retainingSeries == null ? List.of() : new ArrayList<>(retainingSeries.keySet());
        }
    }

    /**
     * Drops the registrations of collected series when a series attaches or
     * detaches the bar. The reclaimer does the same in the background; this keeps
     * the registrations consistent before the reclaimer reached them, or without it
     * if it could not be started. Mutations skip cleared registrations instead of
     * scanning for them.
     */
    private void purgeClearedRetainingSeries() {
        if (retainingSeries == null) {
            return;
        }
        retainingSeries.values().removeIf(registration -> registration.refersTo(null));
        compactRetainingSeries();
    }

    /**
     * Removes {@code registration}, whose series was collected, if it is still one
     * of this bar's registrations, and compacts. A queue entry can arrive late:
     * after the bar dropped the registration itself, or after it was detached and
     * promoted again with new registrations; then nothing changes. Runs under the
     * bar monitor only, takes no series lock and publishes no history change.
     */
    void reclaimRetainingSeries(final Reference<? extends BaseBarSeries> cleared) {
        if (!(cleared instanceof RetainingSeriesRegistration registration)) {
            return;
        }
        synchronized (this) {
            // a cleared registration equals only itself; a single owner never holds a
            // shared registration (compaction replaces it)
            if (retainingSeries != null && retainingSeries.remove(registration) != null) {
                compactRetainingSeries();
            }
        }
    }

    private void compactRetainingSeries() {
        if (retainingSeries == null) {
            return;
        }
        if (retainingSeries.isEmpty()) {
            retainingSeriesOwner = null;
            retainingSeries = null;
            retainingBarReference = null;
        } else if (retainingSeries.size() == 1) {
            // back to the lightweight single-owner registration: not enqueued, no bar
            // reference
            final RetainingSeriesRegistration remaining = retainingSeries.values().iterator().next();
            final BaseBarSeries series = remaining.get();
            if (series == null) {
                retainingSeriesOwner = null;
            } else {
                retainingSeriesOwner = new RetainingSeriesRegistration(series, remaining.firstIndex());
                retainingSeriesOwner.additionalIndexes = remaining.additionalIndexes;
            }
            retainingSeries = null;
            retainingBarReference = null;
        }
    }

    @Override
    public Duration getTimePeriod() {
        return timePeriod;
    }

    @Override
    public Instant getBeginTime() {
        return beginTime;
    }

    @Override
    public Instant getEndTime() {
        return endTime;
    }

    @Override
    public Num getOpenPrice() {
        return openPrice;
    }

    @Override
    public Num getHighPrice() {
        return highPrice;
    }

    @Override
    public Num getLowPrice() {
        return lowPrice;
    }

    @Override
    public Num getClosePrice() {
        return closePrice;
    }

    @Override
    public Num getVolume() {
        return volume;
    }

    @Override
    public Num getAmount() {
        return amount;
    }

    @Override
    public long getTrades() {
        return trades;
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Called directly on a bar retained by {@link ConcurrentBarSeries} instances,
     * this takes their write locks before any field changes; see
     * {@link #addPrice(Num)}.
     */
    @Override
    public void addTrade(Num tradeVolume, Num tradePrice) {
        final MutationState scope = beginDirectMutation();
        Throwable failure = null;
        try {
            applyTrade(tradeVolume, tradePrice);
            publishRetainedBarMutation();
        } catch (RuntimeException | Error cause) {
            failure = cause;
            throw cause;
        } finally {
            endDirectMutation(scope, failure);
        }
    }

    final synchronized RetainedBarMutationPublication deferAddTrade(final BaseBarSeries origin, final Num tradeVolume,
            final Num tradePrice) {
        final MutationState previousState = MUTATION_STATE.get();
        final MutationState deferredState = new MutationState(this, true);
        Throwable failure = null;
        MUTATION_STATE.set(deferredState);
        try {
            addTrade(tradeVolume, tradePrice);
        } catch (RuntimeException | Error cause) {
            failure = cause;
        } finally {
            if (previousState == null) {
                MUTATION_STATE.remove();
            } else {
                MUTATION_STATE.set(previousState);
            }
        }
        return completeDeferredMutation(previousState, deferredState, origin, failure);
    }

    final synchronized RetainedBarMutationPublication deferAddPrice(final BaseBarSeries origin, final Num price) {
        final MutationState previousState = MUTATION_STATE.get();
        final MutationState deferredState = new MutationState(this, true);
        Throwable failure = null;
        MUTATION_STATE.set(deferredState);
        try {
            addPrice(price);
        } catch (RuntimeException | Error cause) {
            failure = cause;
        } finally {
            if (previousState == null) {
                MUTATION_STATE.remove();
            } else {
                MUTATION_STATE.set(previousState);
            }
        }
        return completeDeferredMutation(previousState, deferredState, origin, failure);
    }

    private RetainedBarMutationPublication completeDeferredMutation(final MutationState previousState,
            final MutationState deferredState, final BaseBarSeries origin, final Throwable failure) {
        final boolean nestedMutation = previousState != null && previousState.defersNestedPublication();
        // Subclass overrides and partial failures may mutate without publishing.
        // Match the originating series' fallback for every retaining series.
        final int publicationCount = Math.max(1, deferredState.publicationCount);
        final RetainedBarMutationPublication primaryPublication = captureRetainedBarMutation(publicationCount, origin,
                deferredState.leases, failure);
        final RetainedBarMutationPublication publication = RetainedBarMutationPublication.combine(primaryPublication,
                deferredState.nestedPublications());
        if (nestedMutation) {
            if (publication != null) {
                previousState.deferNestedPublication(publication);
            }
            if (failure != null) {
                rethrow(failure);
            }
            return null;
        }
        return publication;
    }

    private static void rethrow(final Throwable failure) {
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        throw (Error) failure;
    }

    private MutationState currentMutationState() {
        final MutationState state = MUTATION_STATE.get();
        return state != null && state.bar == this ? state : null;
    }

    /**
     * Applies the common OHLCV update for a trade without publishing its retained
     * bar mutation. Subclasses that add trade fields call this before publishing
     * their complete update.
     */
    @SuppressFBWarnings(value = "AT_NONATOMIC_OPERATIONS_ON_SHARED_VARIABLE", justification = "BaseBar mutators are intentionally mutable; concurrent callers must synchronize at the series boundary.")
    final void applyTrade(Num tradeVolume, Num tradePrice) {
        final MutationState previousState = MUTATION_STATE.get();
        MutationState state = currentMutationState();
        final boolean temporaryState = state == null;
        if (temporaryState) {
            state = new MutationState(this, previousState);
            MUTATION_STATE.set(state);
        }
        try {
            state.suppressionDepth++;
            try {
                addPrice(tradePrice);
            } finally {
                state.suppressionDepth--;
                if (temporaryState) {
                    if (previousState == null) {
                        MUTATION_STATE.remove();
                    } else {
                        MUTATION_STATE.set(previousState);
                    }
                }
            }
            volume = volume.plus(tradeVolume);
            amount = amount.plus(tradeVolume.multipliedBy(tradePrice));
            trades++;
        } catch (RuntimeException | Error failure) {
            // A price hook can change OHLC before throwing. Restore the enclosing
            // scope first so direct and nested calls publish through its sink.
            publishRetainedBarMutationAfterFailure(failure);
            throw failure;
        }
    }

    final void publishRetainedBarMutationAfterFailure(final Throwable failure) {
        try {
            publishRetainedBarMutation();
        } catch (RuntimeException | Error notificationFailure) {
            if (notificationFailure != failure) {
                failure.addSuppressed(notificationFailure);
            }
        }
    }

    /**
     * Adds a price to the bar, folding the existing open and close prices into
     * freshly initialized extrema so the OHLC invariant survives every mutation
     * path.
     *
     * <p>
     * Called directly on a bar retained by {@link ConcurrentBarSeries} instances,
     * this takes each series' write lock before any field changes and publishes the
     * mutation to those series before releasing the locks. A reader holding a
     * series read lock therefore never sees the new values under the previous
     * history revision, and the call waits for such readers to finish. The locks
     * are taken in series creation order and the call never waits for one while
     * holding another, so concurrent mutations of a bar shared by several series
     * cannot deadlock each other. Calls made through a series, inside
     * {@link ConcurrentBarSeries#withWriteLock(Runnable)} or from another bar
     * mutation take no further locks: the enclosing operation already serializes
     * its series and publishes the others after the outermost lease is released.
     * Bars retained only by {@link BaseBarSeries} instances, or by no series, take
     * no locks.
     *
     * <p>
     * The guarantee covers the series retaining the bar when the locks are taken. A
     * series that starts retaining it afterwards, and the series of a companion bar
     * that a subclass also changes, are published only after the locks are
     * released: waiting for their locks meanwhile could deadlock with a mutation
     * that holds them. Their readers can therefore see the bar mid-update. A
     * companion bar is not locked or changed atomically with this one.
     */
    @Override
    public void addPrice(Num price) {
        final MutationState scope = beginDirectMutation();
        Throwable failure = null;
        try {
            applyTradePrice(price);
            final MutationState state = currentMutationState();
            if (state == null || state.suppressionDepth == 0) {
                publishRetainedBarMutation();
            }
        } catch (RuntimeException | Error cause) {
            failure = cause;
            publishRetainedBarMutationAfterFailure(cause);
            throw cause;
        } finally {
            endDirectMutation(scope, failure);
        }
    }

    private void applyTradePrice(Num price) {
        if (openPrice == null) {
            openPrice = price;
        }
        final Num priorClose = closePrice;
        closePrice = price;
        if (highPrice == null) {
            highPrice = price;
            if (openPrice.isGreaterThan(highPrice)) {
                highPrice = openPrice;
            }
            if (priorClose != null && priorClose.isGreaterThan(highPrice)) {
                highPrice = priorClose;
            }
        } else if (highPrice.isLessThan(price)) {
            highPrice = price;
        }
        if (lowPrice == null) {
            lowPrice = price;
            if (openPrice.isLessThan(lowPrice)) {
                lowPrice = openPrice;
            }
            if (priorClose != null && priorClose.isLessThan(lowPrice)) {
                lowPrice = priorClose;
            }
        } else if (lowPrice.isGreaterThan(price)) {
            lowPrice = price;
        }
    }

    /**
     * Validates the deserialized state so serialized bars written by external or
     * legacy callers are verified against domain invariants (time attributes, OHLC
     * invariants, non-negative volume/amount/trades) upon deserialization.
     *
     * @param stream the object stream
     * @throws IOException            if deserialization fails
     * @throws ClassNotFoundException if a serialized class is unavailable
     * @throws InvalidObjectException if any serialized field violates domain
     *                                invariants or OHLC numeric implementations
     *                                cannot be compared
     */
    private void readObject(ObjectInputStream stream) throws IOException, ClassNotFoundException {
        stream.defaultReadObject();
        retainingSeriesOwner = null;
        retainingSeries = null;
        retainingBarReference = null;
        if (timePeriod == null || beginTime == null || endTime == null) {
            throw new InvalidObjectException("Time period, begin time, and end time must not be null");
        }
        if (timePeriod.compareTo(Duration.between(beginTime, endTime)) != 0) {
            throw new InvalidObjectException(
                    "The calculated timePeriod between beginTime and endTime does not match the given timePeriod.");
        }
        try {
            validatePrices(openPrice, highPrice, lowPrice, closePrice);
        } catch (IllegalArgumentException | ClassCastException e) {
            final InvalidObjectException invalid = new InvalidObjectException(
                    "Serialized bar violates the OHLC invariant: " + e.getMessage());
            invalid.initCause(e);
            throw invalid;
        }
        if (volume != null && volume.isNegative()) {
            throw new InvalidObjectException("Volume cannot be negative, but was " + volume);
        }
        if (amount != null && amount.isNegative()) {
            throw new InvalidObjectException("Amount cannot be negative, but was " + amount);
        }
        if (trades < 0) {
            throw new InvalidObjectException("Number of trades cannot be negative, but was " + trades);
        }
    }

    /**
     * Starts a direct mutation of this bar by taking the write lock of every
     * {@link ConcurrentBarSeries} retaining it before any field changes, so the
     * mutation and its history revisions become visible to readers of those series
     * together. Takes nothing when a series operation, an enclosing
     * {@link ConcurrentBarSeries#withWriteLock(Runnable)} lease or another bar
     * mutation on this thread already scopes the mutation, and for bars retained
     * only by {@link BaseBarSeries} instances or by no series.
     *
     * <p>
     * A series that starts retaining the bar before the locks are held is locked
     * too. One that starts afterwards is published only after the locks are
     * released, like the series of any other bar the mutation changes.
     *
     * @return the scope to pass to {@link #endDirectMutation}, or {@code null} if
     *         no lock was taken
     */
    final MutationState beginDirectMutation() {
        if (MUTATION_STATE.get() != null || ConcurrentBarSeries.isDeferringRetainedMutationCallbacks()) {
            return null;
        }
        ConcurrentBarSeries[] leases = concurrentRetainingSeries();
        while (leases.length > 0) {
            acquireWriteLeases(leases);
            if (!isRetainedByUnleasedConcurrentSeries(leases)) {
                final MutationState scope = new MutationState(this, leases);
                MUTATION_STATE.set(scope);
                return scope;
            }
            releaseWriteLeases(leases, leases.length);
            leases = concurrentRetainingSeries();
        }
        return null;
    }

    /**
     * Ends a direct mutation. Publishes to the series whose locks the mutation
     * holds before releasing them, and to every other series after: waiting for
     * another series' lock while holding these could deadlock with a mutation that
     * holds it.
     *
     * @param scope   the scope returned by {@link #beginDirectMutation()}
     * @param failure the failure the mutation ended with, or {@code null}; it is
     *                thrown after publication, with publication failures suppressed
     *                into it
     */
    final void endDirectMutation(final MutationState scope, final Throwable failure) {
        if (scope == null) {
            return;
        }
        MUTATION_STATE.remove();
        final RetainedBarMutationPublication publication;
        try {
            publication = completeDeferredMutation(null, scope, null, failure);
        } finally {
            releaseWriteLeases(scope.leases, scope.leases.length);
        }
        publication.publish();
    }

    /**
     * Takes every lock without awaiting one while holding another, so concurrent
     * mutations of a bar shared by several series cannot wait on each other in a
     * cycle. On contention all locks are released, the contended one is awaited and
     * acquisition starts over. Beginning with the first lock in creation order
     * makes competing mutations queue on the same lock, so one of them always
     * proceeds.
     */
    private static void acquireWriteLeases(final ConcurrentBarSeries[] series) {
        while (true) {
            series[0].lockForRetainedMutation();
            int acquired = 1;
            while (acquired < series.length && series[acquired].tryLockForRetainedMutation()) {
                acquired++;
            }
            if (acquired == series.length) {
                return;
            }
            releaseWriteLeases(series, acquired);
            final ConcurrentBarSeries contended = series[acquired];
            contended.lockForRetainedMutation();
            contended.unlockAfterRetainedMutation();
        }
    }

    private static void releaseWriteLeases(final ConcurrentBarSeries[] series, final int count) {
        for (int index = count - 1; index >= 0; index--) {
            series[index].unlockAfterRetainedMutation();
        }
    }

    private static boolean isLeased(final BaseBarSeries series, final ConcurrentBarSeries[] leases) {
        for (final ConcurrentBarSeries lease : leases) {
            if (lease == series) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return whether a concurrent series that is not in {@code leases} retains
     *         this bar
     */
    private boolean isRetainedByUnleasedConcurrentSeries(final ConcurrentBarSeries[] leases) {
        synchronized (this) {
            if (retainingSeries == null) {
                return retainingSeriesOwner != null && retainingSeriesOwner.get() instanceof ConcurrentBarSeries owner
                        && !isLeased(owner, leases);
            }
            for (final RetainingSeriesRegistration registration : retainingSeries.keySet()) {
                if (registration.get() instanceof ConcurrentBarSeries concurrent && !isLeased(concurrent, leases)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Snapshots the concurrent series retaining this bar in lock order. The bar
     * monitor is held only for the snapshot: series operations take their write
     * lock before this monitor, so locking a series while holding it would invert
     * that order.
     */
    private ConcurrentBarSeries[] concurrentRetainingSeries() {
        synchronized (this) {
            if (retainingSeries == null) {
                final BaseBarSeries owner = retainingSeriesOwner == null ? null : retainingSeriesOwner.get();
                return owner instanceof ConcurrentBarSeries concurrentOwner
                        ? new ConcurrentBarSeries[] { concurrentOwner }
                        : NO_WRITE_LEASES;
            }
            final ConcurrentBarSeries[] concurrentSeries = new ConcurrentBarSeries[retainingSeries.size()];
            int count = 0;
            for (final RetainingSeriesRegistration registration : retainingSeries.keySet()) {
                if (registration.get() instanceof ConcurrentBarSeries concurrent) {
                    concurrentSeries[count++] = concurrent;
                }
            }
            if (count == 0) {
                return NO_WRITE_LEASES;
            }
            if (count > 1) {
                Arrays.sort(concurrentSeries, 0, count, LEASE_ORDER);
            }
            return count == concurrentSeries.length ? concurrentSeries : Arrays.copyOf(concurrentSeries, count);
        }
    }

    final void publishRetainedBarMutation() {
        final MutationState state = currentMutationState();
        if (state != null) {
            state.publicationCount++;
            return;
        }
        final MutationState deferredState = MUTATION_STATE.get();
        if (deferredState != null && deferredState.defersNestedPublication()) {
            deferredState.deferNestedPublication(
                    captureRetainedBarMutation(1, null, deferredState.nestedPublicationLeases(), null));
            return;
        }
        captureRetainedBarMutation(1, null, NO_WRITE_LEASES, null).publish();
    }

    private RetainedBarMutationPublication captureRetainedBarMutation(final int publicationCount,
            final BaseBarSeries origin, final ConcurrentBarSeries[] leases, final Throwable failure) {
        final List<RetainedSeriesMutation> mutations;
        synchronized (this) {
            // cleared registrations are skipped below; attach and detach purge them
            if (retainingSeriesOwner == null && retainingSeries == null) {
                mutations = List.of();
            } else {
                final int registrationCount = retainingSeries == null ? 1 : retainingSeries.size();
                mutations = new ArrayList<>(registrationCount);
                if (retainingSeries == null) {
                    final BaseBarSeries series = retainingSeriesOwner.get();
                    if (series != null) {
                        mutations.add(new RetainedSeriesMutation(series, retainingSeriesOwner.firstIndex()));
                    }
                } else {
                    retainingSeries.forEach((registration, ignored) -> {
                        final BaseBarSeries series = registration.get();
                        if (series != null) {
                            mutations.add(new RetainedSeriesMutation(series, registration.firstIndex()));
                        }
                    });
                }
            }
        }
        // The originating series and the leased series hold their write locks for
        // the full mutation: publish their revisions before unlock. Waiting for any
        // other series' lock here could deadlock with a mutation that holds it, so
        // those callbacks stay with the publication for the caller to run after
        // release.
        Throwable publicationFailure = failure;
        if (origin != null || leases.length > 0) {
            final Iterator<RetainedSeriesMutation> iterator = mutations.iterator();
            while (iterator.hasNext()) {
                final RetainedSeriesMutation mutation = iterator.next();
                final BaseBarSeries series = mutation.series();
                if (series != origin && !isLeased(series, leases)) {
                    continue;
                }
                iterator.remove();
                for (int publication = 0; publication < publicationCount; publication++) {
                    try {
                        series.retainedBarMutated(this, mutation.index());
                    } catch (RuntimeException | Error cause) {
                        publicationFailure = RetainedBarMutationPublication.mergeFailures(publicationFailure, cause);
                    }
                }
            }
        }
        return new RetainedBarMutationPublication(this, mutations, publicationCount, publicationFailure);
    }

    /**
     * @return {end time, close price, open price, low price, high price, volume}
     */
    @Override
    public String toString() {
        return String.format(
                "{end time: %1s, close price: %2s, open price: %3s, low price: %4s high price: %5s, volume: %6s}",
                endTime, closePrice, openPrice, lowPrice, highPrice, volume);
    }

    @Override
    public int hashCode() {
        return Objects.hash(beginTime, endTime, timePeriod, openPrice, highPrice, lowPrice, closePrice, volume, amount,
                trades);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null || getClass() != obj.getClass())
            return false;
        final BaseBar other = (BaseBar) obj;
        return Objects.equals(beginTime, other.beginTime) && Objects.equals(endTime, other.endTime)
                && Objects.equals(timePeriod, other.timePeriod) && Objects.equals(openPrice, other.openPrice)
                && Objects.equals(highPrice, other.highPrice) && Objects.equals(lowPrice, other.lowPrice)
                && Objects.equals(closePrice, other.closePrice) && Objects.equals(volume, other.volume)
                && Objects.equals(amount, other.amount) && trades == other.trades;
    }
}
