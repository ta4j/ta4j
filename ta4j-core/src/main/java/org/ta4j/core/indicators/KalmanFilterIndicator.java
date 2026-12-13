/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.ta4j.core.Indicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * KalmanFilterIndicator is a technical analysis indicator that uses the Kalman
 * filter to smooth the values of an underlying indicator. The Kalman filter is
 * a recursive algorithm that estimates the state of a dynamic system from a
 * series of noisy measurements.
 * <p>
 * This indicator is particularly useful for reducing noise and improving the
 * signal-to-noise ratio of an indicator, which can be beneficial for various
 * trading strategies and analysis.
 * <p>
 * The filter initializes at the first index with a finite measurement and
 * usable process and measurement noise. Earlier unavailable inputs do not
 * contribute a zero-valued observation. After initialization, unavailable
 * inputs preserve the last usable state for later recovery.
 * <p>
 * The scalar covariance update avoids subtracting a gain close to one and
 * normalizes by the larger variance if their sum overflows. Positive posterior
 * covariance is therefore retained for finite predicted covariance whenever
 * representable by the series numeric type, including very small measurement
 * noise. If prediction overflows or correction arithmetic cannot be represented
 * in the series numeric context, the current result is unavailable and the
 * filter reinitializes on the next usable observation.
 *
 * @since 0.17
 */
public class KalmanFilterIndicator extends CachedIndicator<Num> {
    private static final KalmanState INVALID_STATE = new KalmanState(NaN.NaN, NaN.NaN, false, false);

    private final Indicator<Num> indicator;
    private final Indicator<Num> processNoiseIndicator;
    private final Indicator<Num> measurementNoiseIndicator;
    private transient volatile StateIndicator stateIndicator;

    /**
     * Constructs a KalmanFilterIndicator with the given indicator and default noise
     * parameters.
     *
     * @param indicator the indicator whose values will be smoothed by the Kalman
     *                  filter
     */
    public KalmanFilterIndicator(Indicator<Num> indicator) {
        this(indicator, 1e-4, 1e-3);
    }

    /**
     * Constructs a KalmanFilterIndicator with the given indicator and custom noise
     * parameters. These parameters control how much the filter trusts the model
     * (process) versus the observations (measurements).
     *
     * @param indicator        the indicator whose values will be smoothed by the
     *                         Kalman filter
     * @param processNoise     the process noise parameter
     * @param measurementNoise the measurement noise parameter
     */
    public KalmanFilterIndicator(Indicator<Num> indicator, double processNoise, double measurementNoise) {
        this(indicator, KalmanNoiseIndicator.constant(indicator.getBarSeries(), processNoise),
                KalmanNoiseIndicator.constant(indicator.getBarSeries(), measurementNoise));
    }

    /**
     * Constructs a KalmanFilterIndicator with dynamic process and measurement
     * noise.
     *
     * <p>
     * Values for both noise indicators are read at the exact source index. An
     * unavailable noise value makes that index unavailable without contaminating
     * later valid state.
     *
     * @param indicator                 indicator whose values will be smoothed
     * @param processNoiseIndicator     dynamic process-noise variance
     * @param measurementNoiseIndicator dynamic measurement-noise variance
     * @since 0.23.1
     */
    public KalmanFilterIndicator(Indicator<Num> indicator, KalmanNoiseIndicator processNoiseIndicator,
            KalmanNoiseIndicator measurementNoiseIndicator) {
        super(indicator, processNoiseIndicator, measurementNoiseIndicator);
        this.indicator = indicator;
        this.processNoiseIndicator = processNoiseIndicator;
        this.measurementNoiseIndicator = measurementNoiseIndicator;
    }

    /**
     * Calculates the Kalman-filtered value of the underlying indicator at the given
     * index.
     *
     * @param index the index for which to calculate the Kalman-filtered value
     * @return the Kalman-filtered value of the underlying indicator at the given
     *         index
     */
    @Override
    protected Num calculate(int index) {
        if (this.indicator.getBarSeries().getBarCount() == 0) {
            return NaN.NaN;
        }

        KalmanState state = stateIndicator().getValue(index);
        if (!state.currentValuesValid()) {
            return NaN.NaN;
        }

        return state.estimate();
    }

    /**
     * Returns the number of bars up to which this indicator calculates unstable
     * values. This typically corresponds to the number of bars required for the
     * underlying indicator to produce reliable results.
     *
     * @return the number of unstable bars
     */
    @Override
    public int getCountOfUnstableBars() {
        return Math.max(indicator.getCountOfUnstableBars(), Math.max(processNoiseIndicator.getCountOfUnstableBars(),
                measurementNoiseIndicator.getCountOfUnstableBars()));
    }

    private StateIndicator stateIndicator() {
        StateIndicator current = stateIndicator;
        if (current == null) {
            synchronized (this) {
                current = stateIndicator;
                if (current == null) {
                    current = new StateIndicator();
                    stateIndicator = current;
                }
            }
        }
        return current;
    }

    private KalmanState initialState(Num measurement, boolean validMeasurement) {
        Num estimate = validMeasurement ? measurement : getBarSeries().numFactory().zero();
        // A placeholder is not an initialized estimate; seed on the first usable bar.
        return new KalmanState(estimate, getBarSeries().numFactory().one(), validMeasurement, validMeasurement);
    }

    private KalmanState correct(KalmanState previous, Num measurement, Num processNoise, Num measurementNoise) {
        try {
            Num predictedErrorCovariance = previous.errorCovariance().plus(processNoise);
            if (!Num.isFinite(predictedErrorCovariance)) {
                return INVALID_STATE;
            }
            boolean predictionLarger = predictedErrorCovariance.isGreaterThan(measurementNoise);
            Num innovationCovariance = predictedErrorCovariance.plus(measurementNoise);
            Num kalmanGain;
            Num errorCovariance;
            if (Num.isFinite(innovationCovariance)) {
                // Preserve terminating divisions in exact decimal contexts. Subtract
                // only when gain <= 1/2; otherwise R*K avoids cancellation.
                kalmanGain = predictedErrorCovariance.dividedBy(innovationCovariance);
                errorCovariance = predictionLarger ? measurementNoise.multipliedBy(kalmanGain)
                        : getBarSeries().numFactory().one().minus(kalmanGain).multipliedBy(predictedErrorCovariance);
            } else {
                Num smaller = predictionLarger ? measurementNoise : predictedErrorCovariance;
                Num larger = predictionLarger ? predictedErrorCovariance : measurementNoise;
                Num ratio = smaller.dividedBy(larger);
                Num denominator = getBarSeries().numFactory().one().plus(ratio);
                kalmanGain = (predictionLarger ? getBarSeries().numFactory().one() : ratio).dividedBy(denominator);
                // P*R/(P+R) without an overflowing sum or product.
                errorCovariance = smaller.dividedBy(denominator);
            }
            Num estimate = previous.estimate().plus(kalmanGain.multipliedBy(measurement.minus(previous.estimate())));
            boolean stateValid = Num.isFinite(estimate) && Num.isFinite(errorCovariance)
                    && !errorCovariance.isNegative();
            return new KalmanState(estimate, errorCovariance, stateValid, stateValid);
        } catch (ArithmeticException unrepresentableCorrection) {
            return INVALID_STATE;
        }
    }

    private final class StateIndicator extends RecursiveCachedIndicator<KalmanState> {

        private StateIndicator() {
            super(KalmanFilterIndicator.this.indicator, KalmanFilterIndicator.this.processNoiseIndicator,
                    KalmanFilterIndicator.this.measurementNoiseIndicator);
        }

        @Override
        protected KalmanState calculate(int index) {
            Num current = KalmanFilterIndicator.this.indicator.getValue(index);
            Num processNoise = processNoiseIndicator.getValue(index);
            Num measurementNoise = measurementNoiseIndicator.getValue(index);
            boolean validMeasurement = Num.isFinite(current) && Num.isFinite(processNoise) && processNoise.isPositive()
                    && Num.isFinite(measurementNoise) && measurementNoise.isPositive();
            int beginIndex = getBarSeries().getBeginIndex();
            if (index <= beginIndex) {
                KalmanState initial = initialState(current, validMeasurement);
                return validMeasurement ? correct(initial, current, processNoise, measurementNoise) : initial;
            }

            KalmanState previous = getValue(index - 1);
            if (!validMeasurement) {
                return new KalmanState(previous.estimate(), previous.errorCovariance(), previous.stateValid(), false);
            }
            if (!previous.stateValid()) {
                return correct(initialState(current, true), current, processNoise, measurementNoise);
            }
            return correct(previous, current, processNoise, measurementNoise);
        }

        @Override
        public int getCountOfUnstableBars() {
            return KalmanFilterIndicator.this.getCountOfUnstableBars();
        }

    }

    private record KalmanState(Num estimate, Num errorCovariance, boolean stateValid, boolean currentValuesValid) {
    }
}
