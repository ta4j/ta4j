/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.ta4j.core.bars.TimeBarBuilderFactory;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Base implementation of a {@link BarSeries}.
 *
 * <p>
 * This is the default choice for single-threaded backtests and deterministic
 * replay workflows. If your pipeline ingests bars/trades concurrently with
 * strategy evaluation, prefer {@link ConcurrentBarSeries}.
 * </p>
 */
public class BaseBarSeries implements BarSeries {

    @Serial
    private static final long serialVersionUID = -1878027009398790126L;
    private static final int BAR_HISTORY_CHANGE_CAPACITY = 64;

    /**
     * The logger.
     */
    private transient Logger log = LoggerFactory.getLogger(getClass());

    /**
     * The name of the bar series.
     */
    private final String name;

    /**
     * The list of bars of the bar series.
     */
    private List<Bar> bars;
    private final BarBuilderFactory barBuilderFactory;

    private final NumFactory numFactory;
    /**
     * True if the current bar series is constrained (i.e. its indexes cannot
     * change), false otherwise.
     */
    private final boolean constrained;
    /**
     * The begin index of the bar series
     */
    private int seriesBeginIndex = -1;
    /**
     * The end index of the bar series.
     */
    private int seriesEndIndex = -1;
    /**
     * The maximum number of bars for the bar series.
     */
    private int maximumBarCount = Integer.MAX_VALUE;
    /**
     * The number of removed bars.
     */
    private int removedBarsCount = 0;
    private long barHistoryRevision;
    private transient Deque<BarHistoryChange> barHistoryChanges;
    /**
     * Snapshot of the current state for callers that already know the current
     * revision. Every mutation replaces it under the monitor once its state is
     * complete, so cache hits on a shared series read it without the monitor. It is
     * {@code null} while {@link #removeExceedingBars()} may run overriding code in
     * mid-mutation, so that code, and any caller after it throws, reads the live
     * state.
     */
    private transient volatile BarSeriesChangeSnapshot currentSnapshot;

    @Serial
    private void readObject(final ObjectInputStream inputStream) throws IOException, ClassNotFoundException {
        inputStream.defaultReadObject();
        // Transient fields are null after deserialization; restore the logger
        // before any retained-bar access can reach the trace-logging branch.
        this.log = LoggerFactory.getLogger(getClass());
        validateDeserializedState();
        this.bars = new ArrayList<>(this.bars);
        publishCurrentSnapshot();
        if (!defersRetainedBarMutationTracking()) {
            attachRetainedBarMutationTracking();
        }
    }

    private synchronized void validateDeserializedState() throws InvalidObjectException {
        if (this.bars == null) {
            throw new InvalidObjectException("bars list cannot be null");
        }
        if (this.numFactory == null) {
            throw new InvalidObjectException("numFactory cannot be null");
        }
        if (this.barBuilderFactory == null) {
            throw new InvalidObjectException("barBuilderFactory cannot be null");
        }
        if (this.barHistoryRevision < 0 || this.barHistoryRevision == Long.MAX_VALUE) {
            throw new InvalidObjectException("Bar history revision must be non-negative and allow a next revision");
        }
        if (this.constrained && this.maximumBarCount != Integer.MAX_VALUE) {
            throw new InvalidObjectException("Constrained series must retain an unbounded maximum bar count");
        }
        if (this.maximumBarCount <= 0 || this.bars.size() > this.maximumBarCount) {
            throw new InvalidObjectException("Maximum bar count must be positive and contain all retained bars");
        }
        for (Bar bar : this.bars) {
            if (bar == null) {
                throw new InvalidObjectException("Retained bars must not contain null");
            }
        }
        if (this.bars.isEmpty()) {
            if (this.seriesBeginIndex != -1 || this.seriesEndIndex != -1 || this.removedBarsCount != 0) {
                throw new InvalidObjectException(
                        "Empty bar series must have beginIndex=-1, endIndex=-1, and removedBarsCount=0");
            }
        } else {
            if (this.seriesEndIndex < this.seriesBeginIndex - 1) {
                throw new InvalidObjectException("End index must be >= to begin index - 1");
            }
            if (this.removedBarsCount < 0 || this.seriesBeginIndex < this.removedBarsCount) {
                throw new InvalidObjectException("Removed bars count must be non-negative and <= begin index");
            }
            if ((long) this.removedBarsCount + this.bars.size() - 1 > Integer.MAX_VALUE) {
                throw new InvalidObjectException("Retained bar indexes exceed the supported integer range");
            }
            if ((long) this.seriesEndIndex >= (long) this.removedBarsCount + this.bars.size()) {
                throw new InvalidObjectException("End index must be within the offset bar list");
            }
        }
    }

    /**
     * Convenience constructor for BaseBarSeries minimizing upfront parameter
     * setting. Defaults to Time-based bars, and DecimalNum values
     *
     * @param name the name of the bar series
     * @param bars the list of bars of the bar series
     */
    public BaseBarSeries(final String name, final List<Bar> bars) {
        this(defaultConfig(name, bars));
    }

    /**
     * Constructor.
     *
     * @param name              the name of the bar series
     * @param bars              the list of bars of the bar series
     * @param seriesBeginIndex  the begin index (inclusive) of the bar series
     * @param seriesEndIndex    the end index (inclusive) of the bar series
     * @param constrained       true to constrain the bar series (i.e. indexes
     *                          cannot change), false otherwise
     * @param numFactory        the factory of numbers used in series {@link Num Num
     *                          implementation}
     * @param barBuilderFactory factory for creating bars of this series
     */
    BaseBarSeries(final String name, final List<Bar> bars, final int seriesBeginIndex, final int seriesEndIndex,
            final boolean constrained, final NumFactory numFactory, final BarBuilderFactory barBuilderFactory) {
        this(validatedConfig(name, bars, seriesBeginIndex, seriesEndIndex, 0, constrained, numFactory,
                barBuilderFactory));
    }

    BaseBarSeries(final String name, final List<Bar> bars, final int seriesBeginIndex, final int seriesEndIndex,
            final int removedBarsCount, final boolean constrained, final NumFactory numFactory,
            final BarBuilderFactory barBuilderFactory) {
        this(validatedConfig(name, bars, seriesBeginIndex, seriesEndIndex, removedBarsCount, constrained, numFactory,
                barBuilderFactory));
    }

    private BaseBarSeries(final Config config) {
        this.name = config.name();
        this.numFactory = config.numFactory();
        this.bars = config.bars();
        this.barBuilderFactory = config.barBuilderFactory();
        this.seriesBeginIndex = config.seriesBeginIndex();
        this.seriesEndIndex = config.seriesEndIndex();
        this.removedBarsCount = config.removedBarsCount();
        this.constrained = config.constrained();
        publishCurrentSnapshot();
        if (!defersRetainedBarMutationTracking()) {
            attachRetainedBarMutationTracking();
        }
    }

    private boolean defersRetainedBarMutationTracking() {
        return this instanceof ConcurrentBarSeries;
    }

    final synchronized void attachRetainedBarMutationTracking() {
        for (int innerIndex = 0; innerIndex < this.bars.size(); innerIndex++) {
            attachBarMutationTracking(this.bars.get(innerIndex), this.removedBarsCount + innerIndex);
        }
    }

    private void attachBarMutationTracking(final Bar bar, final int index) {
        if (bar instanceof BaseBar baseBar) {
            baseBar.attachToBarSeries(this, index);
        }
    }

    private void detachBarMutationTracking(final Bar bar, final int index) {
        if (bar instanceof BaseBar baseBar) {
            baseBar.detachFromBarSeries(this, index);
        }
    }

    /**
     * Records a direct mutation for this retained bar at its registered absolute
     * index. A captured index can become stale while a concurrent callback waits
     * for the series write lock, so the current retained alias is checked before
     * discarding the notification.
     */
    void retainedBarMutated(final BaseBar bar, final int index) {
        synchronized (this) {
            final int innerIndex = index - this.removedBarsCount;
            if (innerIndex >= 0 && innerIndex < this.bars.size() && this.bars.get(innerIndex) == bar) {
                recordBarHistoryChange(index);
                return;
            }
            for (int currentInnerIndex = 0; currentInnerIndex < this.bars.size(); currentInnerIndex++) {
                if (this.bars.get(currentInnerIndex) == bar) {
                    recordBarHistoryChange(this.removedBarsCount + currentInnerIndex);
                    return;
                }
            }
        }
    }

    private static Config defaultConfig(final String name, final List<Bar> bars) {
        List<Bar> copiedBars = new ArrayList<>(Objects.requireNonNull(bars, "bars"));
        return validatedConfig(name, copiedBars, 0, copiedBars.size() - 1, 0, false, DecimalNumFactory.getInstance(),
                new TimeBarBuilderFactory());
    }

    private static Config validatedConfig(final String name, final List<Bar> bars, final int seriesBeginIndex,
            final int seriesEndIndex, final int removedBarsCount, final boolean constrained,
            final NumFactory numFactory, final BarBuilderFactory barBuilderFactory) {
        List<Bar> copiedBars = new ArrayList<>(Objects.requireNonNull(bars, "bars"));
        BarBuilderFactory validatedBarBuilderFactory = Objects.requireNonNull(barBuilderFactory);
        if (copiedBars.isEmpty()) {
            // Bar list empty
            return new Config(name, copiedBars, -1, -1, 0, false, numFactory, validatedBarBuilderFactory);
        }
        // Bar list not empty: checking indexes
        if (seriesEndIndex < seriesBeginIndex - 1) {
            throw new IllegalArgumentException("End index must be >= to begin index - 1");
        }
        if (removedBarsCount < 0 || seriesBeginIndex < removedBarsCount) {
            throw new IllegalArgumentException("Removed bars count must be between zero and the begin index");
        }
        if ((long) seriesEndIndex >= (long) removedBarsCount + copiedBars.size()) {
            throw new IllegalArgumentException("End index must be within the offset bar list");
        }
        return new Config(name, copiedBars, seriesBeginIndex, seriesEndIndex, removedBarsCount, constrained, numFactory,
                validatedBarBuilderFactory);
    }

    /**
     * Cuts a list of bars into a new list of bars that is a subset of it.
     *
     * @param bars       the list of {@link Bar bars}
     * @param startIndex start index of the subset
     * @param endIndex   end index of the subset
     * @return a new list of bars with tick from startIndex (inclusive) to endIndex
     *         (exclusive)
     */
    /**
     * Exclusive end offset into the retained bar list for a subseries request,
     * computed in {@code long} so a series ending at {@link Integer#MAX_VALUE} does
     * not wrap {@code endIndex + 1} negative.
     */
    static int retainedEndOffset(final int startOffset, final int endIndex, final int removedBarsCount,
            final int seriesEndIndex, final int retainedSize) {
        final long requestedEnd = (long) endIndex - removedBarsCount;
        final long seriesEnd = (long) seriesEndIndex + 1L - removedBarsCount;
        final long end = Math.min(Math.min(requestedEnd, seriesEnd), retainedSize);
        return (int) Math.max(Math.max(0L, startOffset), end);
    }

    private static List<Bar> cut(final List<Bar> bars, final int startIndex, final int endIndex) {
        return new ArrayList<>(bars.subList(startIndex, endIndex));
    }

    /**
     * @param series a bar series
     * @param index  an out-of-bounds bar index
     * @return a message for an OutOfBoundsException
     */
    private static String buildOutOfBoundsMessage(final BaseBarSeries series, final int index) {
        return String.format("Size of series: %s bars, %s bars removed, index = %s", series.bars.size(),
                series.removedBarsCount, index);
    }

    private record Config(String name, List<Bar> bars, int seriesBeginIndex, int seriesEndIndex, int removedBarsCount,
            boolean constrained, NumFactory numFactory, BarBuilderFactory barBuilderFactory) {
    }

    private record BarHistoryChange(long revision, int changedIndex) {
    }

    @Override
    public BaseBarSeries getSubSeries(final int startIndex, final int endIndex) {
        if (startIndex < 0) {
            throw new IllegalArgumentException(String.format("the startIndex: %s must not be negative", startIndex));
        }
        if (startIndex >= endIndex) {
            throw new IllegalArgumentException(
                    String.format("the endIndex: %s must be greater than startIndex: %s", endIndex, startIndex));
        }
        final int retainedStartIndex = Math.max(startIndex, this.seriesBeginIndex);
        var builder = new BaseBarSeriesBuilder().withName(getName())
                .withNumFactory(this.numFactory)
                .withMaxBarCount(this.maximumBarCount)
                .withBeginIndex(this.removedBarsCount > 0 ? retainedStartIndex : 0);
        if (!this.bars.isEmpty()) {
            var removedBarsCount = getRemovedBarsCount();
            var start = retainedStartIndex - removedBarsCount;
            var end = retainedEndOffset(start, endIndex, removedBarsCount, this.getEndIndex(), this.bars.size());
            return builder.withBars(cut(this.bars, Math.min(start, end), end)).build();
        }
        return builder.build();
    }

    @Override
    public NumFactory numFactory() {
        return this.numFactory;
    }

    @Override
    public BarBuilder barBuilder() {
        return barBuilderFactory.createBarBuilder(this);
    }

    protected BarBuilderFactory barBuilderFactory() {
        return barBuilderFactory;
    }

    @Override
    public String getName() {
        return this.name;
    }

    @Override
    public Bar getBar(final int i) {
        int innerIndex = i - this.removedBarsCount;
        if (innerIndex < 0) {
            if (i < 0) {
                // Cannot return the i-th bar if i < 0
                throw new IndexOutOfBoundsException(buildOutOfBoundsMessage(this, i));
            }
            if (this.log.isTraceEnabled()) {
                this.log.trace("Bar series `{}` ({} bars): bar {} already removed, use {}-th instead", this.name,
                        this.bars.size(), i, this.removedBarsCount);
            }
            if (this.bars.isEmpty()) {
                throw new IndexOutOfBoundsException(buildOutOfBoundsMessage(this, this.removedBarsCount));
            }
            innerIndex = 0;
        } else if (innerIndex >= this.bars.size()) {
            // Cannot return the n-th bar if n >= bars.size()
            throw new IndexOutOfBoundsException(buildOutOfBoundsMessage(this, i));
        }
        return this.bars.get(innerIndex);
    }

    @Override
    public int getBarCount() {
        if (this.seriesEndIndex < 0) {
            return 0;
        }
        final int startIndex = Math.max(this.removedBarsCount, this.seriesBeginIndex);
        return this.seriesEndIndex - startIndex + 1;
    }

    @Override
    public List<Bar> getBarData() {
        return List.copyOf(this.bars);
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.23.1
     */
    @Override
    public synchronized long getBarHistoryRevision() {
        return this.barHistoryRevision;
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * When {@code sinceRevision} is the current revision, the snapshot is read
     * without locking, so threads that evaluate indicators on one shared series do
     * not block each other. Any other revision is resolved under the series
     * monitor.
     *
     * @since 0.24.1
     */
    @Override
    public BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(final long sinceRevision) {
        final BarSeriesChangeSnapshot snapshot = this.currentSnapshot;
        // null during an append or a capacity change, or if the series reached this
        // thread without safe publication
        if (snapshot != null && snapshot.revision() == sinceRevision) {
            return snapshot;
        }
        synchronized (this) {
            return new BarSeriesChangeSnapshot(this.barHistoryRevision, earliestChangedIndexSince(sinceRevision),
                    this.removedBarsCount - 1, this.maximumBarCount, this.seriesEndIndex);
        }
    }

    /**
     * Publishes the current state for {@link #getBarSeriesChangeSnapshot(long)}.
     * Window and capacity changes need it as well, because they leave the revision
     * unchanged. The monitor keeps a concurrent retained-bar notification from
     * being overwritten with an older revision.
     */
    private synchronized void publishCurrentSnapshot() {
        final BarSeriesChangeSnapshot published = this.currentSnapshot;
        final int removedThroughIndex = this.removedBarsCount - 1;
        if (published == null || published.revision() != this.barHistoryRevision
                || published.removedThroughIndex() != removedThroughIndex
                || published.maximumBarCount() != this.maximumBarCount || published.endIndex() != this.seriesEndIndex) {
            this.currentSnapshot = new BarSeriesChangeSnapshot(this.barHistoryRevision, -1, removedThroughIndex,
                    this.maximumBarCount, this.seriesEndIndex);
        }
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.22.9
     */
    @Override
    @SuppressFBWarnings(value = "AT_STALE_THREAD_WRITE_OF_PRIMITIVE", justification = "BaseBarSeries structural indexes are intentionally single-threaded; concurrent callers must use ConcurrentBarSeries.")
    public void clear() {
        final boolean hadBars = !this.bars.isEmpty();
        for (int innerIndex = 0; innerIndex < this.bars.size(); innerIndex++) {
            detachBarMutationTracking(this.bars.get(innerIndex), this.removedBarsCount + innerIndex);
        }
        this.bars.clear();
        this.seriesBeginIndex = -1;
        this.seriesEndIndex = -1;
        this.removedBarsCount = 0;
        if (hadBars) {
            recordBarHistoryChange(0);
        }
    }

    @Override
    public int getBeginIndex() {
        return this.seriesBeginIndex;
    }

    @Override
    public int getEndIndex() {
        return this.seriesEndIndex;
    }

    @Override
    public int getMaximumBarCount() {
        return this.maximumBarCount;
    }

    boolean isConstrained() {
        return this.constrained;
    }

    @Override
    @SuppressFBWarnings(value = "AT_STALE_THREAD_WRITE_OF_PRIMITIVE", justification = "BaseBarSeries structural indexes are intentionally single-threaded; concurrent callers must use ConcurrentBarSeries.")
    public void setMaximumBarCount(final int maximumBarCount) {
        if (this.constrained) {
            throw new IllegalStateException("Cannot set a maximum bar count on a constrained bar series");
        }
        if (maximumBarCount <= 0) {
            throw new IllegalArgumentException("Maximum bar count must be strictly positive");
        }
        this.currentSnapshot = null;
        this.maximumBarCount = maximumBarCount;
        removeExceedingBars();
        publishCurrentSnapshot();
    }

    @Override
    public int getRemovedBarsCount() {
        return this.removedBarsCount;
    }

    /**
     * @throws NullPointerException if {@code bar} is {@code null}
     * @throws ArithmeticException  if appending would advance a retained or logical
     *                              absolute index beyond {@link Integer#MAX_VALUE}
     */
    @Override
    @SuppressFBWarnings(value = "AT_STALE_THREAD_WRITE_OF_PRIMITIVE", justification = "BaseBarSeries structural indexes are intentionally single-threaded; concurrent callers must use ConcurrentBarSeries.")
    public void addBar(final Bar bar, final boolean replace) {
        Objects.requireNonNull(bar, "bar must not be null");
        if (!numFactory.produces(bar.getClosePrice())) {
            throw new IllegalArgumentException(
                    String.format("Cannot add Bar with data type: %s to series with datatype: %s",
                            bar.getClosePrice().getClass(), this.numFactory.one().getClass()));
        }

        if (!this.bars.isEmpty()) {
            if (replace) {
                final int lastBarIndex = this.bars.size() - 1;
                final int absoluteLastBarIndex = Math.addExact(this.removedBarsCount, lastBarIndex);
                final Bar previousBar = this.bars.set(lastBarIndex, bar);
                detachBarMutationTracking(previousBar, absoluteLastBarIndex);
                attachBarMutationTracking(bar, absoluteLastBarIndex);
                recordBarHistoryChange(absoluteLastBarIndex);
                return;
            }
            final int lastBarIndex = this.bars.size() - 1;
            final Instant seriesEndTime = this.bars.get(lastBarIndex).getEndTime();
            if (!bar.getEndTime().isAfter(seriesEndTime)) {
                throw new IllegalArgumentException(
                        String.format("Cannot add a bar with end time:%s that is <= to series end time: %s",
                                bar.getEndTime(), seriesEndTime));
            }
        }

        final int newBarIndex = Math.addExact(this.removedBarsCount, this.bars.size());
        this.currentSnapshot = null;
        this.bars.add(bar);
        if (this.seriesBeginIndex == -1) {
            // The begin index is set to 0 if not already initialized:
            this.seriesBeginIndex = 0;
        }
        this.seriesEndIndex = newBarIndex;
        attachBarMutationTracking(bar, this.seriesEndIndex);
        removeExceedingBars();
        publishCurrentSnapshot();
    }

    /**
     * Replaces a bar at the provided series index without changing bar count or
     * indices.
     *
     * @param index the series index to replace
     * @param bar   the replacement bar
     *
     * @throws NullPointerException      if {@code bar} is {@code null}
     * @throws IllegalArgumentException  if the bar does not match the series
     *                                   numFactory
     * @throws IndexOutOfBoundsException if the index is outside the current series
     *                                   window
     * @since 0.22.9
     */
    public void replaceBar(final int index, final Bar bar) {
        Objects.requireNonNull(bar, "bar must not be null");
        if (!numFactory.produces(bar.getClosePrice())) {
            throw new IllegalArgumentException(
                    String.format("Cannot add Bar with data type: %s to series with datatype: %s",
                            bar.getClosePrice().getClass(), this.numFactory.one().getClass()));
        }
        if (index < this.seriesBeginIndex || index > this.seriesEndIndex || this.bars.isEmpty()) {
            throw new IndexOutOfBoundsException(buildOutOfBoundsMessage(this, index));
        }
        final int innerIndex = index - this.removedBarsCount;
        if (innerIndex < 0 || innerIndex >= this.bars.size()) {
            throw new IndexOutOfBoundsException(buildOutOfBoundsMessage(this, index));
        }
        final Bar previousBar = this.bars.set(innerIndex, bar);
        detachBarMutationTracking(previousBar, index);
        attachBarMutationTracking(bar, index);
        recordBarHistoryChange(index);
    }

    final BaseBar.RetainedBarMutationPublication mutateLastBarTrade(final Num tradeVolume, final Num tradePrice) {
        final Bar lastBar = getLastBar();
        final long revisionBeforeMutation = getBarHistoryRevision();
        final BaseBar.RetainedBarMutationPublication publication;
        if (lastBar instanceof BaseBar baseBar) {
            publication = baseBar.deferAddTrade(this, tradeVolume, tradePrice);
        } else {
            lastBar.addTrade(tradeVolume, tradePrice);
            publication = null;
        }
        if (getBarHistoryRevision() == revisionBeforeMutation) {
            recordBarHistoryChange(this.seriesEndIndex);
        }
        return publication;
    }

    final BaseBar.RetainedBarMutationPublication mutateLastBarPrice(final Num price) {
        final Bar lastBar = getLastBar();
        final long revisionBeforeMutation = getBarHistoryRevision();
        final BaseBar.RetainedBarMutationPublication publication;
        if (lastBar instanceof BaseBar baseBar) {
            publication = baseBar.deferAddPrice(this, price);
        } else {
            lastBar.addPrice(price);
            publication = null;
        }
        if (getBarHistoryRevision() == revisionBeforeMutation) {
            recordBarHistoryChange(this.seriesEndIndex);
        }
        return publication;
    }

    @Override
    public void addTrade(final Number tradeVolume, final Number tradePrice) {
        addTrade(numFactory().numOf(tradeVolume), numFactory().numOf(tradePrice));
    }

    @Override
    public void addTrade(final Num tradeVolume, final Num tradePrice) {
        final BaseBar.RetainedBarMutationPublication publication = mutateLastBarTrade(tradeVolume, tradePrice);
        if (publication != null) {
            publication.publish();
        }
    }

    @Override
    public void addPrice(final Num price) {
        final BaseBar.RetainedBarMutationPublication publication = mutateLastBarPrice(price);
        if (publication != null) {
            publication.publish();
        }
    }

    private synchronized void recordBarHistoryChange(final int changedIndex) {
        this.barHistoryRevision++;
        if (this.barHistoryChanges == null) {
            this.barHistoryChanges = new ArrayDeque<>(BAR_HISTORY_CHANGE_CAPACITY);
        } else if (this.barHistoryChanges.size() == BAR_HISTORY_CHANGE_CAPACITY) {
            this.barHistoryChanges.removeFirst();
        }
        this.barHistoryChanges.addLast(new BarHistoryChange(this.barHistoryRevision, changedIndex));
        publishCurrentSnapshot();
    }

    private synchronized int earliestChangedIndexSince(final long sinceRevision) {
        if (sinceRevision == this.barHistoryRevision) {
            return -1;
        }
        if (sinceRevision < 0L || sinceRevision > this.barHistoryRevision || this.barHistoryChanges == null
                || this.barHistoryChanges.isEmpty()) {
            return 0;
        }
        BarHistoryChange oldestChange = this.barHistoryChanges.getFirst();
        if (sinceRevision < oldestChange.revision() - 1L) {
            return 0;
        }
        int earliestChangedIndex = Integer.MAX_VALUE;
        for (BarHistoryChange change : this.barHistoryChanges) {
            if (change.revision() > sinceRevision) {
                earliestChangedIndex = Math.min(earliestChangedIndex, change.changedIndex());
            }
        }
        return earliestChangedIndex == Integer.MAX_VALUE ? 0 : earliestChangedIndex;
    }

    /**
     * Removes the first N bars that exceed the {@link #maximumBarCount}.
     */
    @SuppressFBWarnings(value = "AT_NONATOMIC_OPERATIONS_ON_SHARED_VARIABLE", justification = "BaseBarSeries structural indexes are intentionally single-threaded; concurrent callers must use ConcurrentBarSeries.")
    protected void removeExceedingBars() {
        final int barCount = this.bars.size();
        if (barCount > this.maximumBarCount) {
            // Removing old bars
            final int nbBarsToRemove = barCount - this.maximumBarCount;
            for (int index = 0; index < nbBarsToRemove; index++) {
                detachBarMutationTracking(this.bars.get(index), this.removedBarsCount + index);
            }
            if (nbBarsToRemove == 1) {
                this.bars.removeFirst();
            } else {
                this.bars.subList(0, nbBarsToRemove).clear();
            }
            // Updating removed bars count
            this.removedBarsCount += nbBarsToRemove;
            this.seriesBeginIndex = Math.max(this.seriesBeginIndex, this.removedBarsCount);
            publishCurrentSnapshot();
        }
    }

}
