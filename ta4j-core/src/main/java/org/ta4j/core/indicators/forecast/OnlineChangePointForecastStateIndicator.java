/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.ta4j.core.criteria.ReturnRepresentation;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.indicators.ReturnIndicator;
import org.ta4j.core.indicators.forecast.state.OnlineChangePointForecastState;
import org.ta4j.core.indicators.forecast.state.ReturnForecastStateIndicator;
import org.ta4j.core.indicators.forecast.state.ReturnMoments;
import org.ta4j.core.indicators.forecast.state.RunLengthPosterior;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Estimates log-return regime moments and run-length uncertainty with Bayesian
 * online change-point detection.
 *
 * <p>
 * The shortest operator path uses an expected regime length of 100
 * observations, retains run lengths through 252, reports the top five
 * hypotheses, and becomes stable after 20 consecutive valid observations:
 *
 * <pre>{@code
 * OnlineChangePointForecastStateIndicator states = new OnlineChangePointForecastStateIndicator(logReturns);
 * }</pre>
 *
 * <p>
 * Advanced construction keeps assumptions explicit:
 *
 * <pre>{@code
 * OnlineChangePointForecastStateIndicator states = OnlineChangePointForecastStateIndicator.builder(logReturns)
 *         .expectedRunLength(150)
 *         .maximumRunLength(500)
 *         .topRunLengthCount(8)
 *         .minimumObservationCount(30)
 *         .recentChangeWindow(10)
 *         .build();
 * }</pre>
 *
 * <p>
 * The filter uses a constant hazard, a Normal-Inverse-Gamma conjugate model,
 * Student-t predictive densities, and log-space normalization. In the
 * untruncated constant-hazard filter, the posterior probability of run length
 * zero equals that hazard. Hard tail truncation and renormalization can
 * increase it slightly, but it still is not a responsive change signal.
 * Therefore, {@link OnlineChangePointForecastState#recentChangeProbability()}
 * reports posterior mass over run lengths zero through the configured recent
 * window. A non-finite input resets the filter, and the full valid-run warm-up
 * is required again.
 *
 * <p>
 * Following the Adams-MacKay indexing convention, run length zero has prior
 * sufficient statistics and an empty associated run. The current observation is
 * incorporated into growth components only; this keeps the component parameters
 * aligned with the predictive probabilities used by the recurrence.
 *
 * <p>
 * The posterior for every evaluated bar is cached with one component per
 * retained run length, so memory grows with evaluated bars times
 * {@code maximumRunLength + 1}. The run length is therefore limited to 10,000;
 * use a series {@code maximumBarCount} to bound the number of cached bars on
 * long or live histories.
 *
 * @since 0.23.1
 */
public final class OnlineChangePointForecastStateIndicator extends AbstractIndicator<OnlineChangePointForecastState>
        implements ReturnForecastStateIndicator<OnlineChangePointForecastState> {

    /** Largest accepted {@code maximumRunLength}. */
    static final int MAX_RUN_LENGTH = 10_000;

    private final ReturnIndicator returnIndicator;
    private final double expectedRunLength;
    private final int maximumRunLength;
    private final int topRunLengthCount;
    private final int minimumObservationCount;
    private final int recentChangeWindow;
    private final double priorMean;
    private final double priorMeanPrecision;
    private final double priorShape;
    private final double priorScale;
    private final transient int unstableBarCount;
    private transient volatile PosteriorModel posteriorModel;

    /**
     * Creates online change-point state with operator defaults.
     *
     * @param returnIndicator log-return source
     * @since 0.23.1
     */
    public OnlineChangePointForecastStateIndicator(ReturnIndicator returnIndicator) {
        this(builder(returnIndicator));
    }

    OnlineChangePointForecastStateIndicator(ReturnIndicator returnIndicator, double expectedRunLength,
            int maximumRunLength, int topRunLengthCount, int minimumObservationCount, int recentChangeWindow,
            double priorMean, double priorMeanPrecision, double priorShape, double priorScale) {
        this(builder(returnIndicator).expectedRunLength(expectedRunLength)
                .maximumRunLength(maximumRunLength)
                .topRunLengthCount(topRunLengthCount)
                .minimumObservationCount(minimumObservationCount)
                .recentChangeWindow(recentChangeWindow)
                .priorMean(priorMean)
                .priorMeanPrecision(priorMeanPrecision)
                .priorShape(priorShape)
                .priorScale(priorScale));
    }

    private OnlineChangePointForecastStateIndicator(Builder builder) {
        super(validatedReturnIndicator(builder).getBarSeries());
        this.returnIndicator = builder.returnIndicator;
        this.expectedRunLength = builder.expectedRunLength;
        this.maximumRunLength = builder.maximumRunLength;
        this.topRunLengthCount = builder.topRunLengthCount;
        this.minimumObservationCount = builder.minimumObservationCount;
        this.recentChangeWindow = builder.recentChangeWindow;
        this.priorMean = builder.priorMean;
        this.priorMeanPrecision = builder.priorMeanPrecision;
        this.priorShape = builder.priorShape;
        this.priorScale = builder.priorScale;
        this.unstableBarCount = Math.addExact(returnIndicator.getCountOfUnstableBars(), minimumObservationCount - 1);
        int historyStart = getBarSeries().getRemovedBarsCount();
        this.posteriorModel = new PosteriorModel(historyStart, newPosteriorIndicator(historyStart));
    }

    /**
     * Starts an advanced online change-point builder.
     *
     * @param returnIndicator log-return source
     * @return builder with operator defaults
     * @since 0.23.1
     */
    public static Builder builder(ReturnIndicator returnIndicator) {
        return new Builder(returnIndicator);
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.23.1
     */
    @Override
    public ReturnIndicator getReturnIndicator() {
        return returnIndicator;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.23.1
     */
    @Override
    public ReturnRepresentation getReturnRepresentation() {
        return ReturnRepresentation.LOG;
    }

    /**
     * Returns the inclusive run-length boundary represented by each state's recent
     * change probability.
     *
     * @return configured recent-change window
     * @since 0.23.1
     */
    public int getRecentChangeWindow() {
        return recentChangeWindow;
    }

    /**
     * Returns the largest retained run length, which bounds how much posterior
     * state each evaluation step allocates.
     *
     * @return largest retained run length
     * @since 0.29.1
     */
    public int getMaximumRunLength() {
        return maximumRunLength;
    }

    /**
     * Returns state at the requested source index.
     *
     * @param index source index
     * @return stable state when the valid-run warm-up and numeric checks pass;
     *         otherwise unavailable state
     * @since 0.23.1
     */
    @Override
    public OnlineChangePointForecastState getValue(int index) {
        for (int attempt = 0; attempt < 2; attempt++) {
            int historyStart = getBarSeries().getRemovedBarsCount();
            if (index < historyStart) {
                return OnlineChangePointForecastState.unstable(index, 0, recentChangeWindow);
            }
            ChangePointPosterior.Frame frame = posteriorModel(historyStart).getValue(index);
            if (getBarSeries().getRemovedBarsCount() == historyStart) {
                return toState(index, frame);
            }
        }
        return OnlineChangePointForecastState.unstable(index, 0, recentChangeWindow);
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.23.1
     */
    @Override
    public int getCountOfUnstableBars() {
        return unstableBarCount;
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * The posterior is rebuilt from the retained window whenever the series head
     * advances, so previously published states change and dependent forecasts must
     * be recomputed.
     *
     * @since 0.24.2
     */
    @Override
    public boolean restartsAfterHeadAdvance() {
        return true;
    }

    private OnlineChangePointForecastState toState(int index, ChangePointPosterior.Frame frame) {
        if (!frame.isAvailable() || frame.observationCount < minimumObservationCount) {
            return OnlineChangePointForecastState.unstable(index, frame.observationCount, recentChangeWindow);
        }
        try {
            NumFactory numFactory = getBarSeries().numFactory();
            List<Integer> orderedRunLengths = new ArrayList<>(frame.size());
            for (int runLength = 0; runLength < frame.size(); runLength++) {
                orderedRunLengths.add(runLength);
            }
            orderedRunLengths.sort((left, right) -> {
                int probabilityOrder = Double.compare(frame.logProbabilities[right], frame.logProbabilities[left]);
                return probabilityOrder != 0 ? probabilityOrder : Integer.compare(left, right);
            });
            int publishedCount = Math.min(topRunLengthCount, orderedRunLengths.size());
            List<RunLengthPosterior> candidates = new ArrayList<>(publishedCount);
            for (int position = 0; position < publishedCount; position++) {
                int runLength = orderedRunLengths.get(position);
                double probability = Math.exp(frame.logProbabilities[runLength]);
                if (probability == 0d && Double.isFinite(frame.logProbabilities[runLength])) {
                    throw new ArithmeticException("posterior probability underflowed primitive precision");
                }
                double variance = frame.scales[runLength] / (frame.shapes[runLength] - 1d);
                if (variance == 0d && frame.scales[runLength] > 0d) {
                    throw new ArithmeticException("posterior variance underflowed primitive precision");
                }
                RunLengthPosterior posterior = new RunLengthPosterior(runLength,
                        normalizedNum(probability, numFactory, "posterior probability"),
                        normalizedNum(frame.means[runLength], numFactory, "posterior mean"),
                        normalizedNum(variance, numFactory, "posterior variance"));
                candidates.add(posterior);
            }
            candidates.sort(OnlineChangePointForecastStateIndicator::comparePosteriors);
            List<RunLengthPosterior> topRunLengths = List.copyOf(candidates);
            RunLengthPosterior mostLikely = topRunLengths.get(0);

            double recentProbability = 0d;
            int lastRecentRunLength = Math.min(recentChangeWindow, frame.size() - 1);
            for (int runLength = 0; runLength <= lastRecentRunLength; runLength++) {
                recentProbability += Math.exp(frame.logProbabilities[runLength]);
            }
            recentProbability = Math.max(0d, Math.min(1d, recentProbability));
            Num recentChangeProbability = normalizedNum(recentProbability, numFactory, "recent change probability");
            ReturnMoments moments = ReturnMoments.stable(index, frame.observationCount, ReturnRepresentation.LOG,
                    mostLikely.mean(), mostLikely.mean(), mostLikely.variance());
            return OnlineChangePointForecastState.stable(moments, recentChangeWindow, recentChangeProbability,
                    mostLikely.runLength(), topRunLengths);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            return OnlineChangePointForecastState.unstable(index, frame.observationCount, recentChangeWindow);
        }
    }

    private PosteriorFrameIndicator posteriorModel(int historyStart) {
        PosteriorModel current = posteriorModel;
        if (current != null && current.historyStart() == historyStart) {
            return current.indicator();
        }
        synchronized (this) {
            current = posteriorModel;
            if (current == null || current.historyStart() != historyStart) {
                current = new PosteriorModel(historyStart, newPosteriorIndicator(historyStart));
                posteriorModel = current;
            }
            return current.indicator();
        }
    }

    private PosteriorFrameIndicator newPosteriorIndicator(int historyStart) {
        return new PosteriorFrameIndicator(returnIndicator, historyStart, expectedRunLength, maximumRunLength,
                priorMean, priorMeanPrecision, priorShape, priorScale);
    }

    private static int comparePosteriors(RunLengthPosterior left, RunLengthPosterior right) {
        if (left.probability().isGreaterThan(right.probability())) {
            return -1;
        }
        if (left.probability().isLessThan(right.probability())) {
            return 1;
        }
        return Integer.compare(left.runLength(), right.runLength());
    }

    private static Num normalizedNum(double value, NumFactory numFactory, String fieldName) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(fieldName + " must be finite");
        }
        Num normalized = numFactory.numOf(value);
        if (!Num.isFinite(normalized) || (normalized.isZero() && value != 0d)) {
            throw new IllegalArgumentException(fieldName + " cannot be represented by the series factory");
        }
        return normalized;
    }

    private static ReturnIndicator validatedReturnIndicator(Builder builder) {
        builder.validate();
        return builder.returnIndicator;
    }

    /**
     * Builder for advanced online change-point assumptions.
     *
     * @since 0.23.1
     */
    public static final class Builder {

        private final ReturnIndicator returnIndicator;
        private double expectedRunLength = 100d;
        private int maximumRunLength = 252;
        private int topRunLengthCount = 5;
        private int minimumObservationCount = 20;
        private int recentChangeWindow = 5;
        private double priorMean;
        private double priorMeanPrecision = 1e-4d;
        private double priorShape = 2d;
        private double priorScale = 1e-4d;

        private Builder(ReturnIndicator returnIndicator) {
            this.returnIndicator = Objects.requireNonNull(returnIndicator, "returnIndicator must not be null");
        }

        /**
         * Sets the constant-hazard expected regime length.
         *
         * @param value finite expected observations greater than one
         * @return this builder
         * @since 0.23.1
         */
        public Builder expectedRunLength(double value) {
            expectedRunLength = value;
            return this;
        }

        /**
         * Sets the largest retained run length.
         *
         * @param value positive retained run length, at most 10,000
         * @return this builder
         * @since 0.23.1
         */
        public Builder maximumRunLength(int value) {
            maximumRunLength = value;
            return this;
        }

        /**
         * Sets the number of posterior summaries exposed in stable state.
         *
         * @param value positive count no larger than the complete posterior shape
         * @return this builder
         * @since 0.23.1
         */
        public Builder topRunLengthCount(int value) {
            topRunLengthCount = value;
            return this;
        }

        /**
         * Sets the consecutive valid observations required for stable state.
         *
         * @param value positive warm-up count whose combination with the source warm-up
         *              fits in an {@code int}
         * @return this builder
         * @since 0.23.1
         */
        public Builder minimumObservationCount(int value) {
            minimumObservationCount = value;
            return this;
        }

        /**
         * Sets the inclusive run-length boundary used by recent change probability.
         *
         * @param value positive boundary no larger than the maximum run length
         * @return this builder
         * @since 0.23.1
         */
        public Builder recentChangeWindow(int value) {
            recentChangeWindow = value;
            return this;
        }

        /**
         * Sets the Normal-Inverse-Gamma prior mean.
         *
         * @param value finite prior mean
         * @return this builder
         * @since 0.23.1
         */
        public Builder priorMean(double value) {
            priorMean = value;
            return this;
        }

        /**
         * Sets the positive prior precision of the mean.
         *
         * @param value finite positive precision
         * @return this builder
         * @since 0.23.1
         */
        public Builder priorMeanPrecision(double value) {
            priorMeanPrecision = value;
            return this;
        }

        /**
         * Sets the Inverse-Gamma shape.
         *
         * @param value finite shape greater than one that produces a representable
         *              predictive density
         * @return this builder
         * @since 0.23.1
         */
        public Builder priorShape(double value) {
            priorShape = value;
            return this;
        }

        /**
         * Sets the positive Inverse-Gamma scale.
         *
         * @param value finite positive scale that produces representable prior variance
         *              and predictive density
         * @return this builder
         * @since 0.23.1
         */
        public Builder priorScale(double value) {
            priorScale = value;
            return this;
        }

        /**
         * Builds the configured state estimator.
         *
         * @return online change-point indicator
         * @since 0.23.1
         */
        public OnlineChangePointForecastStateIndicator build() {
            return new OnlineChangePointForecastStateIndicator(this);
        }

        private void validate() {
            if (returnIndicator.getReturnRepresentation() != ReturnRepresentation.LOG) {
                throw new IllegalArgumentException("returnIndicator must use ReturnRepresentation.LOG");
            }
            if (!Double.isFinite(expectedRunLength) || expectedRunLength <= 1d) {
                throw new IllegalArgumentException("expectedRunLength must be finite and > 1");
            }
            if (maximumRunLength < 1 || maximumRunLength > MAX_RUN_LENGTH) {
                throw new IllegalArgumentException("maximumRunLength must be in [1, " + MAX_RUN_LENGTH + "]");
            }
            if (topRunLengthCount < 1 || topRunLengthCount > maximumRunLength + 1) {
                throw new IllegalArgumentException("topRunLengthCount must be in [1, maximumRunLength + 1]");
            }
            if (minimumObservationCount < 1) {
                throw new IllegalArgumentException("minimumObservationCount must be >= 1");
            }
            int sourceUnstableBars = returnIndicator.getCountOfUnstableBars();
            if (sourceUnstableBars < 0) {
                throw new IllegalArgumentException("returnIndicator unstable bar count must be >= 0");
            }
            try {
                Math.addExact(sourceUnstableBars, minimumObservationCount - 1);
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("combined unstable bar count exceeds Integer.MAX_VALUE", exception);
            }
            if (recentChangeWindow < 1 || recentChangeWindow > maximumRunLength) {
                throw new IllegalArgumentException("recentChangeWindow must be in [1, maximumRunLength]");
            }
            if (!Double.isFinite(priorMean)) {
                throw new IllegalArgumentException("priorMean must be finite");
            }
            if (!Double.isFinite(priorMeanPrecision) || priorMeanPrecision <= 0d) {
                throw new IllegalArgumentException("priorMeanPrecision must be finite and > 0");
            }
            if (!Double.isFinite(priorShape) || priorShape <= 1d) {
                throw new IllegalArgumentException("priorShape must be finite and > 1");
            }
            if (!Double.isFinite(priorScale) || priorScale <= 0d) {
                throw new IllegalArgumentException("priorScale must be finite and > 0");
            }
            double priorVariance = priorScale / (priorShape - 1d);
            double priorPredictiveLogDensity = ChangePointPosterior.studentTLogDensity(priorMean, priorMean,
                    priorMeanPrecision, priorShape, priorScale);
            if (!Double.isFinite(priorVariance) || priorVariance <= 0d || !Double.isFinite(priorPredictiveLogDensity)) {
                throw new IllegalArgumentException(
                        "prior parameters must produce representable variance and predictive density");
            }
        }
    }

    private static final class PosteriorFrameIndicator extends RecursiveCachedIndicator<ChangePointPosterior.Frame> {

        private final ReturnIndicator source;
        private final int historyStart;
        private final ChangePointPosterior posterior;

        private PosteriorFrameIndicator(ReturnIndicator source, int historyStart, double expectedRunLength,
                int maximumRunLength, double priorMean, double priorMeanPrecision, double priorShape,
                double priorScale) {
            super(source);
            this.source = source;
            this.historyStart = historyStart;
            this.posterior = new ChangePointPosterior(expectedRunLength, maximumRunLength, priorMean,
                    priorMeanPrecision, priorShape, priorScale);
        }

        @Override
        protected ChangePointPosterior.Frame calculate(int index) {
            Num value = source.getValue(index);
            double observation = ChangePointPosterior.finitePrimitive(value);
            int sourceUnstableBars = source.getCountOfUnstableBars();
            if (index < historyStart || index - historyStart < sourceUnstableBars || !Double.isFinite(observation)) {
                return ChangePointPosterior.Frame.unavailable();
            }
            ChangePointPosterior.Frame previous = index == historyStart ? posterior.initial() : getValue(index - 1);
            if (!previous.isAvailable()) {
                previous = posterior.initial();
            }
            return posterior.advance(previous, observation);
        }

        @Override
        public int getCountOfUnstableBars() {
            return source.getCountOfUnstableBars();
        }
    }

    private record PosteriorModel(int historyStart, PosteriorFrameIndicator indicator) {
    }
}
