/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.helpers.FixedNumIndicator;
import org.ta4j.core.indicators.regime.StandardizedReturnIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;

public class ChangePointProbabilityIndicatorTest {

    private static final int BAR_COUNT = 600;

    private static double[] gaussian(long seed, int count, double mean, double sigma) {
        Random random = new Random(seed);
        double[] values = new double[count];
        for (int i = 0; i < count; i++) {
            values[i] = mean + sigma * random.nextGaussian();
        }
        return values;
    }

    private static double[] withMeanShift(int count, int shiftIndex, double shift) {
        double[] values = gaussian(23L, count, 0, 1);
        for (int i = shiftIndex; i < count; i++) {
            values[i] += shift;
        }
        return values;
    }

    /**
     * Random-walk closes whose per-bar volatility jumps from 1% to 4% at
     * {@code stepIndex}.
     */
    private static BarSeries volatilityStepSeries(int count, int stepIndex) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        Random random = new Random(29L);
        double logPrice = Math.log(100);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                logPrice += (i < stepIndex ? 0.01 : 0.04) * random.nextGaussian();
            }
            series.barBuilder().closePrice(Math.exp(logPrice)).add();
        }
        return series;
    }

    private static ChangePointProbabilityIndicator probabilityOf(double[] observations) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(new double[observations.length])
                .build();
        return new ChangePointProbabilityIndicator(new FixedNumIndicator(series, observations));
    }

    @Test
    public void stableRandomWalkRarelySignalsAndAVolatilityStepDoes() {
        BarSeries series = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(series);

        int unstableBars = probability.getCountOfUnstableBars();
        assertThat(unstableBars).isEqualTo(61 + 19);
        assertThat(probability.getValue(unstableBars - 1).isNaN()).isTrue();
        assertThat(probability.getValue(unstableBars).isNaN()).isFalse();

        double stableMean = 0;
        for (int i = 150; i < 400; i++) {
            stableMean += probability.getValue(i).doubleValue();
        }
        stableMean /= 250;
        double stepMaximum = 0;
        for (int i = 400; i < 420; i++) {
            stepMaximum = Math.max(stepMaximum, probability.getValue(i).doubleValue());
        }
        assertThat(stableMean).isLessThan(0.25);
        assertThat(stepMaximum).isGreaterThan(0.5);
    }

    @Test
    public void meanShiftInStandardizedObservationsIsDetected() {
        ChangePointProbabilityIndicator probability = probabilityOf(withMeanShift(300, 200, 3));

        assertThat(probability.getCountOfUnstableBars()).isEqualTo(19);
        assertThat(probability.getValue(18).isNaN()).isTrue();
        assertThat(probability.getValue(199).doubleValue()).isLessThan(0.5);
        double afterShift = 0;
        for (int i = 200; i < 210; i++) {
            afterShift = Math.max(afterShift, probability.getValue(i).doubleValue());
        }
        assertThat(afterShift).isGreaterThan(0.9);
        // Once the new regime is established, the recent-change probability fades.
        assertThat(probability.getValue(290).doubleValue()).isLessThan(0.5);
    }

    @Test
    public void undefinedObservationRestartsTheWarmUp() {
        double[] observations = gaussian(31L, 80, 0, 1);
        observations[40] = Double.NaN;
        ChangePointProbabilityIndicator probability = probabilityOf(observations);

        assertThat(probability.getValue(39).isNaN()).isFalse();
        assertThat(probability.getValue(40).isNaN()).isTrue();
        assertThat(probability.getValue(59).isNaN()).isTrue();
        assertThat(probability.getValue(60).isNaN()).isFalse();
    }

    @Test
    public void randomAccessReplaysFromCheckpointsToTheSameValues() {
        BarSeries series = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator sequential = new ChangePointProbabilityIndicator(series);
        Num[] expected = new Num[BAR_COUNT];
        for (int i = 0; i < BAR_COUNT; i++) {
            expected[i] = sequential.getValue(i);
        }

        ChangePointProbabilityIndicator random = new ChangePointProbabilityIndicator(series);
        for (int index : new int[] { 599, 300, 257, 90, 513, 598 }) {
            assertSameValue(index, expected[index], random.getValue(index));
        }
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        BarSeries full = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator onFull = new ChangePointProbabilityIndicator(full);

        BarSeries growing = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        ChangePointProbabilityIndicator onGrowing = new ChangePointProbabilityIndicator(growing);
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        bounded.setMaximumBarCount(150);
        ChangePointProbabilityIndicator onBounded = new ChangePointProbabilityIndicator(bounded);
        for (int i = 0; i < BAR_COUNT; i++) {
            Num close = full.getBar(i).getClosePrice();
            growing.barBuilder().closePrice(close).add();
            bounded.barBuilder().closePrice(close).add();
            Num expected = onFull.getValue(i);
            assertSameValue(i, expected, onGrowing.getValue(i));
            // A bounded series that is read on every bar carries the filter forward.
            assertSameValue(i, expected, onBounded.getValue(i));
        }
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 2)
                .build();
        Indicator<Num> observations = new StandardizedReturnIndicator(series);
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 1, 500, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 500, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 5, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 10_001, 10));
        assertThrows(NullPointerException.class, () -> new ChangePointProbabilityIndicator((Indicator<Num>) null));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport
                .serializationSeries(DoubleNumFactory.getInstance());
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new StandardizedReturnIndicator(series), 50, 200, 5);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series, probability, 150, 159);
        assertThat(probability.getExpectedRunLength()).isEqualTo(50d);
        assertThat(probability.getMaximumRunLength()).isEqualTo(200);
        assertThat(probability.getRecentRunLength()).isEqualTo(5);
    }

    private static void assertSameValue(int index, Num expected, Num actual) {
        if (expected.isNaN()) {
            assertThat(actual.isNaN()).as("NaN at index %s", index).isTrue();
        } else {
            assertThat(actual.doubleValue()).as("value at index %s", index)
                    .isCloseTo(expected.doubleValue(), within(1e-12));
        }
    }
}
