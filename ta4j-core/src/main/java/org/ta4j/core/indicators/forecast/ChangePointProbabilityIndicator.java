/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.regime.StandardizedReturnIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Probability that a change point occurred within the last few bars, from
 * Bayesian online change-point detection (Adams and MacKay).
 *
 * <pre>
 * value[i] = P(run length at i &lt; recentRunLength | observations up to i)
 * </pre>
 *
 * <p>
 * The filter uses a constant hazard {@code 1 / expectedRunLength}, keeps run
 * lengths through {@code maximumRunLength}, and models each run with a
 * Normal-Inverse-Gamma (Normal-Gamma) conjugate prior and Student-t predictive
 * densities, the same recursion as
 * {@link OnlineChangePointForecastStateIndicator}. The prior (mean 0, mean
 * precision 1, shape 2, scale 1) assumes standardized observations with roughly
 * unit variance, such as {@link StandardizedReturnIndicator}, which the
 * {@link BarSeries} constructor uses on close prices. The defaults are an
 * expected run length of 100 bars, a maximum run length of 500 and a recent
 * window of 10 bars.
 *
 * <p>
 * Values are {@code NaN} until 20 consecutive valid observations have been seen
 * ({@code observation warm-up + 19} bars). An undefined observation resets the
 * filter, and the 20-observation warm-up starts again.
 *
 * <p>
 * Each bar costs O({@code maximumRunLength}) for sequential reads. Unlike
 * {@link OnlineChangePointForecastStateIndicator}, which caches the full
 * posterior of every bar, this indicator keeps only the latest posterior plus a
 * checkpoint every 256 bars, so memory per bar stays small on long 1h
 * histories. Random reads replay from the nearest checkpoint. The posterior
 * depends on every observation since the filter last reset, so on a bounded
 * series it carries state computed from bars that were since removed; a replay
 * that needs removed bars restarts the filter at the first retained bar.
 *
 * <p>
 * The retained posteriors are tied to the history revision of every series the
 * observations read. When a published bar change reaches an index the filter
 * already consumed, the posteriors from that index onward are discarded and
 * rebuilt from an earlier one. A head advance keeps them unless the source
 * graph reanchors to the retained window, which restarts the filter. The
 * posterior of the terminal bar is never retained, so updates to a forming bar
 * replay at most one step. A replay during which the consumed history or a
 * retained head changed returns a transient {@code NaN} and keeps no state.
 *
 * @see <a href="https://arxiv.org/abs/0710.3742">Adams and MacKay, Bayesian
 *      Online Changepoint Detection</a>
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class ChangePointProbabilityIndicator extends CachedIndicator<Num> {

    /** Default expected run length (inverse of the constant hazard). */
    public static final double DEFAULT_EXPECTED_RUN_LENGTH = 100d;

    /** Default largest retained run length. */
    public static final int DEFAULT_MAXIMUM_RUN_LENGTH = 500;

    /** Default exclusive run-length bound of a "recent" change point. */
    public static final int DEFAULT_RECENT_RUN_LENGTH = 10;

    /** Consecutive valid observations required before values are published. */
    static final int MINIMUM_OBSERVATION_COUNT = 20;

    /** Distance between retained posterior checkpoints. */
    static final int CHECKPOINT_INTERVAL = 256;

    private final Indicator<Num> observationIndicator;
    private final double expectedRunLength;
    private final int maximumRunLength;
    private final int recentRunLength;
    private final transient ChangePointPosterior posterior;
    private final transient Object filterLock = new Object();
    // Guarded by filterLock.
    private final transient TreeMap<Integer, ChangePointPosterior.Frame> checkpoints = new TreeMap<>();
    private transient int cursorIndex = -1;
    private transient ChangePointPosterior.Frame cursorFrame;
    // Every series the observations read, this indicator's own first.
    private final transient BarSeries[] sourceSeries;
    // Guarded by filterLock, one entry per source series.
    private final transient long[] sourceRevisions;
    private final transient int[] sourceBeginIndexes;
    private final transient int[] sourceEndIndexes;

    /**
     * Creates change-point probability of standardized close-price returns with
     * default settings.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public ChangePointProbabilityIndicator(BarSeries series) {
        this(new StandardizedReturnIndicator(series));
    }

    /**
     * Creates change-point probability of standardized observations with default
     * settings.
     *
     * @param observationIndicator observations with roughly unit variance
     * @since 0.30.2
     */
    public ChangePointProbabilityIndicator(Indicator<Num> observationIndicator) {
        this(observationIndicator, DEFAULT_EXPECTED_RUN_LENGTH, DEFAULT_MAXIMUM_RUN_LENGTH, DEFAULT_RECENT_RUN_LENGTH);
    }

    /**
     * Creates change-point probability of standardized observations.
     *
     * @param observationIndicator observations with roughly unit variance
     * @param expectedRunLength    expected bars between change points (finite,
     *                             greater than 1)
     * @param maximumRunLength     largest retained run length (in
     *                             {@code [recentRunLength, 10000]})
     * @param recentRunLength      exclusive run-length bound counted as a recent
     *                             change point (at least 1)
     * @since 0.30.2
     */
    public ChangePointProbabilityIndicator(Indicator<Num> observationIndicator, double expectedRunLength,
            int maximumRunLength, int recentRunLength) {
        super(Objects.requireNonNull(observationIndicator, "observationIndicator must not be null"));
        if (!Double.isFinite(expectedRunLength) || expectedRunLength <= 1d) {
            throw new IllegalArgumentException("expectedRunLength must be finite and > 1");
        }
        if (recentRunLength < 1) {
            throw new IllegalArgumentException("recentRunLength must be >= 1");
        }
        if (maximumRunLength < recentRunLength
                || maximumRunLength > OnlineChangePointForecastStateIndicator.MAX_RUN_LENGTH) {
            throw new IllegalArgumentException("maximumRunLength must be in [recentRunLength, "
                    + OnlineChangePointForecastStateIndicator.MAX_RUN_LENGTH + "]");
        }
        try {
            Math.addExact(observationIndicator.getCountOfUnstableBars(), MINIMUM_OBSERVATION_COUNT - 1);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("combined unstable bar count exceeds Integer.MAX_VALUE", exception);
        }
        this.observationIndicator = observationIndicator;
        this.expectedRunLength = expectedRunLength;
        this.maximumRunLength = maximumRunLength;
        this.recentRunLength = recentRunLength;
        this.posterior = new ChangePointPosterior(expectedRunLength, maximumRunLength, 0d, 1d, 2d, 1d);
        this.sourceSeries = seriesOf(this, observationIndicator);
        this.sourceRevisions = new long[sourceSeries.length];
        this.sourceBeginIndexes = new int[sourceSeries.length];
        this.sourceEndIndexes = new int[sourceSeries.length];
        Arrays.fill(sourceRevisions, -1L);
        Arrays.fill(sourceBeginIndexes, -1);
        Arrays.fill(sourceEndIndexes, -1);
    }

    private static BarSeries[] seriesOf(Indicator<?> indicator, Indicator<?> source) {
        Set<BarSeries> series = Collections.newSetFromMap(new IdentityHashMap<>());
        List<BarSeries> ordered = new ArrayList<>();
        if (indicator.getBarSeries() != null && series.add(indicator.getBarSeries())) {
            ordered.add(indicator.getBarSeries());
        }
        Set<Indicator<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Indicator<?>> pending = new ArrayDeque<>();
        pending.add(source);
        while (!pending.isEmpty()) {
            Indicator<?> current = pending.removeLast();
            if (!visited.add(current)) {
                continue;
            }
            BarSeries currentSeries = current.getBarSeries();
            if (currentSeries != null && series.add(currentSeries)) {
                ordered.add(currentSeries);
            }
            pending.addAll(current.getDependencies());
        }
        return ordered.toArray(new BarSeries[0]);
    }

    @Override
    protected Num calculate(int index) {
        ChangePointPosterior.Frame frame;
        synchronized (filterLock) {
            frame = advanceTo(index);
        }
        if (frame == null) {
            markResultTransient();
            return NaN.NaN;
        }
        if (!frame.isAvailable() || frame.observationCount < MINIMUM_OBSERVATION_COUNT) {
            return NaN.NaN;
        }
        double probability = 0d;
        int lastRecentRunLength = Math.min(recentRunLength, frame.size()) - 1;
        for (int runLength = 0; runLength <= lastRecentRunLength; runLength++) {
            probability += Math.exp(frame.logProbabilities[runLength]);
        }
        // The posterior lives in primitive log space; Num has no log-sum-exp.
        Num value;
        try {
            value = getBarSeries().numFactory().numOf(Math.max(0d, Math.min(1d, probability)));
        } catch (ArithmeticException exception) {
            // A factory whose rounding forbids inexact results cannot represent it.
            return NaN.NaN;
        }
        return Num.isFinite(value) ? value : NaN.NaN;
    }

    /**
     * Rolls the filter forward to {@code index} from the newest usable retained
     * posterior (the cursor or a checkpoint) or from the first retained bar.
     *
     * @return the posterior after {@code index}, or {@code null} when a transient
     *         observation or a concurrent history change stopped the replay
     */
    private ChangePointPosterior.Frame advanceTo(int index) {
        BarSeries series = getBarSeries();
        boolean reanchored = false;
        for (int i = 0; i < sourceSeries.length; i++) {
            // Dependency series share absolute indexes with this one.
            BarSeries.BarSeriesChangeSnapshot change = sourceSeries[i].getBarSeriesChangeSnapshot(sourceRevisions[i]);
            discardChangedState(change.earliestChangedIndex(), sourceEndIndexes[i]);
            sourceEndIndexes[i] = sourceSeries[i].getEndIndex();
            sourceRevisions[i] = change.revision();
            int sourceBeginIndex = sourceSeries[i].getBeginIndex();
            if (sourceBeginIndexes[i] >= 0 && sourceBeginIndex != sourceBeginIndexes[i]) {
                reanchored |= requiresFullResetAfterHeadAdvanceOf(sourceSeries[i]);
            }
            sourceBeginIndexes[i] = sourceBeginIndex;
        }
        int beginIndex = series.getBeginIndex();
        int replayBeginIndex = beginIndex;
        for (int sourceBeginIndex : sourceBeginIndexes) {
            replayBeginIndex = Math.max(replayBeginIndex, sourceBeginIndex);
        }
        if (reanchored) {
            // A source that reanchors to the retained window breaks the chain.
            checkpoints.clear();
            cursorFrame = null;
            cursorIndex = -1;
        }
        int endIndex = series.getEndIndex();
        // A pruned index reads the first retained bar.
        int target = Math.max(index, beginIndex);
        checkpoints.headMap(beginIndex - 1).clear();
        if (cursorFrame != null && cursorIndex + 1 < beginIndex) {
            cursorFrame = null;
            cursorIndex = -1;
        }
        if (cursorFrame != null && cursorIndex == target) {
            return cursorFrame;
        }

        ChangePointPosterior.Frame frame = ChangePointPosterior.Frame.unavailable();
        int from = replayBeginIndex;
        Map.Entry<Integer, ChangePointPosterior.Frame> checkpoint = checkpoints.floorEntry(target);
        if (checkpoint != null && checkpoint.getKey() == target) {
            return checkpoint.getValue();
        }
        if (checkpoint != null && checkpoint.getKey() + 1 >= replayBeginIndex) {
            frame = checkpoint.getValue();
            from = checkpoint.getKey() + 1;
        }
        if (cursorFrame != null && cursorIndex < target && cursorIndex + 1 >= replayBeginIndex
                && cursorIndex + 1 >= from) {
            frame = cursorFrame;
            from = cursorIndex + 1;
        }

        // A terminal bar can change without a revision change, so only frames
        // below every source series' terminal bar are retained.
        int retainableEnd = endIndex - 1;
        for (BarSeries source : sourceSeries) {
            retainableEnd = Math.min(retainableEnd, source.getEndIndex() - 1);
        }
        int sourceUnstableBars = observationIndicator.getCountOfUnstableBars();
        List<Map.Entry<Integer, ChangePointPosterior.Frame>> newCheckpoints = new ArrayList<>();
        int newCursorIndex = -1;
        ChangePointPosterior.Frame newCursorFrame = null;
        for (int step = from; step <= target; step++) {
            if (!frame.isAvailable() && step - replayBeginIndex < sourceUnstableBars) {
                // A new seed waits for the source warm-up without reading it.
                frame = ChangePointPosterior.Frame.unavailable();
            } else {
                Num value;
                try {
                    value = readNonTransient(observationIndicator::getValue, step);
                } catch (TransientValueException exception) {
                    return null;
                }
                double observation = ChangePointPosterior.finitePrimitive(value);
                frame = Double.isFinite(observation)
                        ? posterior.advance(frame.isAvailable() ? frame : posterior.initial(), observation)
                        : ChangePointPosterior.Frame.unavailable();
            }
            if (step <= retainableEnd) {
                if (step % CHECKPOINT_INTERVAL == 0) {
                    newCheckpoints.add(Map.entry(step, frame));
                }
                newCursorIndex = step;
                newCursorFrame = frame;
            }
            if (step == target) {
                break;
            }
        }

        for (int i = 0; i < sourceSeries.length; i++) {
            if (sourceSeries[i].getBeginIndex() != sourceBeginIndexes[i]) {
                // The head moved during the replay, so a pruned read may have
                // returned a later bar.
                return null;
            }
            if (sourceRevisions[i] >= 0L) {
                int changed = sourceSeries[i].getBarSeriesChangeSnapshot(sourceRevisions[i]).earliestChangedIndex();
                if (changed >= 0 && changed <= target) {
                    return null;
                }
            }
        }
        for (Map.Entry<Integer, ChangePointPosterior.Frame> entry : newCheckpoints) {
            checkpoints.put(entry.getKey(), entry.getValue());
        }
        if (newCursorFrame != null && (cursorFrame == null || newCursorIndex > cursorIndex)) {
            cursorIndex = newCursorIndex;
            cursorFrame = newCursorFrame;
        }
        return frame;
    }

    /**
     * Drops retained posteriors that consumed history changed at or after an index.
     */
    private void discardChangedState(int earliestChangedIndex, int previousEndIndex) {
        if (earliestChangedIndex < 0) {
            return;
        }
        boolean retainsState = cursorFrame != null || !checkpoints.isEmpty();
        if (retainsState && earliestChangedIndex <= previousEndIndex
                && !sourceCanReconstructInputAt(earliestChangedIndex)) {
            // A replay from the edit would mix truncated source values with a
            // full-history prefix, so the posterior restarts at the retained head.
            checkpoints.clear();
            cursorFrame = null;
            cursorIndex = -1;
            return;
        }
        checkpoints.tailMap(earliestChangedIndex, true).clear();
        if (cursorFrame != null && cursorIndex >= earliestChangedIndex) {
            cursorFrame = null;
            cursorIndex = -1;
        }
    }

    @Override
    protected boolean hasRecursiveDependencies() {
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return observationIndicator.getCountOfUnstableBars() + MINIMUM_OBSERVATION_COUNT - 1;
    }

    /**
     * @return the observation source
     * @since 0.30.2
     */
    public Indicator<Num> getObservationIndicator() {
        return observationIndicator;
    }

    /**
     * @return expected bars between change points
     * @since 0.30.2
     */
    public double getExpectedRunLength() {
        return expectedRunLength;
    }

    /**
     * @return the largest retained run length
     * @since 0.30.2
     */
    public int getMaximumRunLength() {
        return maximumRunLength;
    }

    /**
     * @return the exclusive run-length bound counted as a recent change point
     * @since 0.30.2
     */
    public int getRecentRunLength() {
        return recentRunLength;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " expectedRunLength: " + expectedRunLength + " maximumRunLength: "
                + maximumRunLength + " recentRunLength: " + recentRunLength;
    }
}
