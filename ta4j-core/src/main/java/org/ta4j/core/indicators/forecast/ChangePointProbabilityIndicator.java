/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import java.util.Map;
import java.util.Objects;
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
        this.observationIndicator = observationIndicator;
        this.expectedRunLength = expectedRunLength;
        this.maximumRunLength = maximumRunLength;
        this.recentRunLength = recentRunLength;
        this.posterior = new ChangePointPosterior(expectedRunLength, maximumRunLength, 0d, 1d, 2d, 1d);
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
        Num value = getBarSeries().numFactory().numOf(Math.max(0d, Math.min(1d, probability)));
        return Num.isFinite(value) ? value : NaN.NaN;
    }

    /**
     * Rolls the filter forward to {@code index} from the cursor, the nearest usable
     * checkpoint or the first retained bar.
     *
     * @return the posterior after {@code index}, or {@code null} when a transient
     *         observation stopped the replay
     */
    private ChangePointPosterior.Frame advanceTo(int index) {
        int beginIndex = getBarSeries().getBeginIndex();
        checkpoints.headMap(beginIndex - 1).clear();
        ChangePointPosterior.Frame frame;
        int from;
        if (cursorFrame != null && cursorIndex < index && cursorIndex + 1 >= beginIndex) {
            frame = cursorFrame;
            from = cursorIndex + 1;
        } else {
            Map.Entry<Integer, ChangePointPosterior.Frame> checkpoint = checkpoints.floorEntry(index - 1);
            if (checkpoint != null) {
                frame = checkpoint.getValue();
                from = checkpoint.getKey() + 1;
            } else {
                frame = ChangePointPosterior.Frame.unavailable();
                from = beginIndex;
            }
        }
        int sourceUnstableBars = observationIndicator.getCountOfUnstableBars();
        for (int step = from; step <= index; step++) {
            Num value;
            try {
                value = readNonTransient(observationIndicator::getValue, step);
            } catch (TransientValueException exception) {
                return null;
            }
            double observation = ChangePointPosterior.finitePrimitive(value);
            if (step - beginIndex < sourceUnstableBars || !Double.isFinite(observation)) {
                frame = ChangePointPosterior.Frame.unavailable();
            } else {
                frame = posterior.advance(frame.isAvailable() ? frame : posterior.initial(), observation);
            }
            if (step % CHECKPOINT_INTERVAL == 0) {
                checkpoints.put(step, frame);
            }
            cursorIndex = step;
            cursorFrame = frame;
        }
        return frame;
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
