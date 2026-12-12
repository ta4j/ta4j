/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import java.util.Arrays;

import org.apache.commons.math3.special.Gamma;
import org.ta4j.core.num.Num;

/**
 * Constant-hazard Bayesian online change-point recursion (Adams and MacKay)
 * with a Normal-Inverse-Gamma conjugate model and Student-t predictive
 * densities, shared by the online change-point indicators of this package.
 *
 * <p>
 * Instances are immutable; {@link Frame} holds one step's posterior over run
 * lengths in log space.
 */
final class ChangePointPosterior {

    private final int maximumRunLength;
    private final double logHazard;
    private final double logSurvival;
    private final double priorMean;
    private final double priorMeanPrecision;
    private final double priorShape;
    private final double priorScale;

    ChangePointPosterior(double expectedRunLength, int maximumRunLength, double priorMean, double priorMeanPrecision,
            double priorShape, double priorScale) {
        this.maximumRunLength = maximumRunLength;
        double hazard = 1d / expectedRunLength;
        this.logHazard = Math.log(hazard);
        this.logSurvival = Math.log1p(-hazard);
        this.priorMean = priorMean;
        this.priorMeanPrecision = priorMeanPrecision;
        this.priorShape = priorShape;
        this.priorScale = priorScale;
    }

    /** @return the prior frame: run length zero with probability one */
    Frame initial() {
        return Frame.initial(priorMean, priorMeanPrecision, priorShape, priorScale);
    }

    /**
     * Advances the posterior by one observation.
     *
     * @param previous    available posterior before the observation
     * @param observation finite observation
     * @return updated posterior, or an unavailable frame on numeric failure
     */
    Frame advance(Frame previous, double observation) {
        int resultSize = previous.size() > maximumRunLength ? previous.size() : previous.size() + 1;
        double[] logWeights = new double[resultSize];
        double[] means = new double[resultSize];
        double[] precisions = new double[resultSize];
        double[] shapes = new double[resultSize];
        double[] scales = new double[resultSize];
        Arrays.fill(logWeights, Double.NEGATIVE_INFINITY);
        means[0] = priorMean;
        precisions[0] = priorMeanPrecision;
        shapes[0] = priorShape;
        scales[0] = priorScale;

        for (int runLength = 0; runLength < previous.size(); runLength++) {
            double logPredictive = studentTLogDensity(observation, previous.means[runLength],
                    previous.precisions[runLength], previous.shapes[runLength], previous.scales[runLength]);
            if (!Double.isFinite(logPredictive)) {
                continue;
            }
            double previousWeight = previous.logProbabilities[runLength] + logPredictive;
            logWeights[0] = logAdd(logWeights[0], previousWeight + logHazard);
            int grownRunLength = runLength + 1;
            if (grownRunLength < resultSize) {
                logWeights[grownRunLength] = previousWeight + logSurvival;
                updateComponent(observation, previous.means[runLength], previous.precisions[runLength],
                        previous.shapes[runLength], previous.scales[runLength], grownRunLength, means, precisions,
                        shapes, scales);
            }
        }

        double logEvidence = logSum(logWeights);
        if (!Double.isFinite(logEvidence)) {
            return Frame.unavailable();
        }
        for (int runLength = 0; runLength < resultSize; runLength++) {
            logWeights[runLength] -= logEvidence;
            if (Double.isNaN(logWeights[runLength])
                    || !validComponent(means[runLength], precisions[runLength], shapes[runLength], scales[runLength])) {
                return Frame.unavailable();
            }
        }
        return new Frame(previous.observationCount + 1, logWeights, means, precisions, shapes, scales);
    }

    private static void updateComponent(double observation, double mean, double precision, double shape, double scale,
            int target, double[] means, double[] precisions, double[] shapes, double[] scales) {
        double updatedPrecision = precision + 1d;
        double meanWeight = precision / updatedPrecision;
        double observationWeight = 1d / updatedPrecision;
        means[target] = meanWeight * mean + observationWeight * observation;
        precisions[target] = updatedPrecision;
        shapes[target] = shape + 0.5d;
        scales[target] = scale + scaledSquaredDifference(observation, mean, precision, updatedPrecision);
    }

    private static double scaledSquaredDifference(double observation, double mean, double precision,
            double updatedPrecision) {
        double magnitude = Math.max(Math.abs(observation), Math.abs(mean));
        if (magnitude == 0d) {
            return 0d;
        }
        double scaledDifference = observation / magnitude - mean / magnitude;
        double rootWeight = Math.sqrt(precision / updatedPrecision) / Math.sqrt(2d);
        double rootIncrement = magnitude * rootWeight * Math.abs(scaledDifference);
        return rootIncrement * rootIncrement;
    }

    private static boolean validComponent(double mean, double precision, double shape, double scale) {
        return Double.isFinite(mean) && Double.isFinite(precision) && precision > 0d && Double.isFinite(shape)
                && shape > 1d && Double.isFinite(scale) && scale > 0d;
    }

    static double studentTLogDensity(double observation, double mean, double precision, double shape, double scale) {
        double degreesOfFreedom = 2d * shape;
        double logPredictiveScaleSquared = Math.log(scale) + Math.log(precision + 1d) - Math.log(shape)
                - Math.log(precision);
        if (!Double.isFinite(degreesOfFreedom) || degreesOfFreedom <= 0d
                || !Double.isFinite(logPredictiveScaleSquared)) {
            return Double.NaN;
        }
        double logDifference = logAbsoluteDifference(observation, mean);
        double logRatio = logDifference == Double.NEGATIVE_INFINITY ? Double.NEGATIVE_INFINITY
                : 2d * logDifference - Math.log(degreesOfFreedom) - logPredictiveScaleSquared;
        double logKernel = logOnePlusExp(logRatio);
        return Gamma.logGamma((degreesOfFreedom + 1d) * 0.5d) - Gamma.logGamma(degreesOfFreedom * 0.5d)
                - 0.5d * (Math.log(degreesOfFreedom) + Math.log(Math.PI) + logPredictiveScaleSquared)
                - 0.5d * (degreesOfFreedom + 1d) * logKernel;
    }

    private static double logAbsoluteDifference(double left, double right) {
        if (left == right) {
            return Double.NEGATIVE_INFINITY;
        }
        double magnitude = Math.max(Math.abs(left), Math.abs(right));
        return Math.log(magnitude) + Math.log(Math.abs(left / magnitude - right / magnitude));
    }

    private static double logOnePlusExp(double value) {
        if (value == Double.NEGATIVE_INFINITY) {
            return 0d;
        }
        return value > 0d ? value + Math.log1p(Math.exp(-value)) : Math.log1p(Math.exp(value));
    }

    private static double logAdd(double left, double right) {
        if (left == Double.NEGATIVE_INFINITY) {
            return right;
        }
        if (right == Double.NEGATIVE_INFINITY) {
            return left;
        }
        double maximum = Math.max(left, right);
        return maximum + Math.log(Math.exp(left - maximum) + Math.exp(right - maximum));
    }

    private static double logSum(double[] values) {
        double maximum = Double.NEGATIVE_INFINITY;
        for (double value : values) {
            maximum = Math.max(maximum, value);
        }
        if (!Double.isFinite(maximum)) {
            return Double.NaN;
        }
        double total = 0d;
        for (double value : values) {
            total += Math.exp(value - maximum);
        }
        return maximum + Math.log(total);
    }

    static double finitePrimitive(Num value) {
        if (!Num.isFinite(value)) {
            return Double.NaN;
        }
        double primitive = value.doubleValue();
        return Double.isFinite(primitive) && (primitive != 0d || value.isZero()) ? primitive : Double.NaN;
    }

    static final class Frame {

        final int observationCount;
        final double[] logProbabilities;
        final double[] means;
        final double[] precisions;
        final double[] shapes;
        final double[] scales;

        private Frame(int observationCount, double[] logProbabilities, double[] means, double[] precisions,
                double[] shapes, double[] scales) {
            this.observationCount = observationCount;
            this.logProbabilities = logProbabilities;
            this.means = means;
            this.precisions = precisions;
            this.shapes = shapes;
            this.scales = scales;
        }

        private static Frame initial(double priorMean, double priorMeanPrecision, double priorShape,
                double priorScale) {
            return new Frame(0, new double[] { 0d }, new double[] { priorMean }, new double[] { priorMeanPrecision },
                    new double[] { priorShape }, new double[] { priorScale });
        }

        static Frame unavailable() {
            return new Frame(0, new double[0], new double[0], new double[0], new double[0], new double[0]);
        }

        int size() {
            return logProbabilities.length;
        }

        boolean isAvailable() {
            return size() > 0;
        }
    }
}
