/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.indicators.numeric.NumericIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.serialization.ComponentDescriptor;
import org.ta4j.core.serialization.IndicatorSerialization;

import java.util.Arrays;
import java.util.List;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

public class KalmanFilterIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {
    private Indicator<Num> closePrice;

    public KalmanFilterIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 15, 20, 22, 30, 50).build();
        closePrice = new ClosePriceIndicator(series);
    }

    @Test
    public void preservesCovarianceWhenGainRoundsToOne() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 10).build();
        KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series), 1e-20, 1e-20);

        Assertions.assertEquals(0.0, subject.getValue(0).doubleValue());
        Assertions.assertEquals(6.666666666666667, subject.getValue(1).doubleValue(), 1e-13);
    }

    @Test
    public void preservesTerminatingRecurrencesInExactDecimalContexts() {
        for (MathContext context : new MathContext[] { MathContext.UNLIMITED,
                new MathContext(16, RoundingMode.UNNECESSARY) }) {
            NumFactory exactFactory = DecimalNumFactory.getInstance(context);
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(exactFactory).withData(0, 10).build();
            KalmanNoiseIndicator processNoise = new KalmanNoiseIndicator(
                    new FixedIndicator<>(series, exactFactory.numOf("0.5"), exactFactory.numOf("0.125")));
            KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series), processNoise,
                    KalmanNoiseIndicator.constant(series, 0.5));

            Assertions.assertEquals(exactFactory.zero(), subject.getValue(0));
            Assertions.assertEquals(exactFactory.numOf(5), subject.getValue(1));
        }
    }

    @Test
    public void unrepresentableCorrectionReturnsNaNAndReseedsInExactDecimalContexts() {
        for (MathContext context : new MathContext[] { MathContext.UNLIMITED,
                new MathContext(16, RoundingMode.UNNECESSARY) }) {
            NumFactory exactFactory = DecimalNumFactory.getInstance(context);
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(exactFactory).withData(0, 10).build();
            KalmanNoiseIndicator noise = new KalmanNoiseIndicator(
                    new FixedIndicator<>(series, exactFactory.one(), exactFactory.numOf("0.5")));
            ClosePriceIndicator close = new ClosePriceIndicator(series);
            KalmanFilterIndicator subject = new KalmanFilterIndicator(close, noise, noise);

            Assertions.assertTrue(subject.getValue(0).isNaN());
            Assertions.assertEquals(exactFactory.numOf(10), subject.getValue(1));
            Assertions.assertEquals(exactFactory.numOf(10), new KalmanFilterIndicator(close, noise, noise).getValue(1));
        }
    }

    @Test
    public void extremeAndOrdinaryVariancesMatchIndependentJosephReference() {
        double[] measurements = { 0, 10, -5, 20 };
        for (double variance : new double[] { 1e-200, 1e-20, 1e-4, 1, 1e200, 1e308 }) {
            double[] noise = { variance, variance, variance, variance };
            assertJosephReference(measurements, noise, noise);
        }
        // The gain underflows at index 1; its representable posterior must survive
        // for the later change in measurement noise.
        assertJosephReference(new double[] { 0, 0, 0, 10 }, new double[] { 1e-200, 1e-200, 1e-200, 1e-200 },
                new double[] { 1e-200, 1e200, 1e-200, 1e-200 });
    }

    @Test
    public void changingNoiseMatchesIndependentReferenceAcrossLongHistory() {
        int count = 256;
        double[] measurements = new double[count];
        double[] processNoise = new double[count];
        double[] measurementNoise = new double[count];
        for (int index = 0; index < count; index++) {
            measurements[index] = index % 11 - 5;
            processNoise[index] = index % 3 == 0 ? 1e-20 : 2e-20;
            measurementNoise[index] = index % 5 == 0 ? 3e-20 : 1e-20;
        }
        assertJosephReference(measurements, processNoise, measurementNoise);
    }

    @Test
    public void predictedCovarianceOverflowRetainsInvalidStateRecovery() {
        double[] measurements = { 0, 10, 20, 30 };
        double[] noise = { Double.MAX_VALUE, Double.MAX_VALUE, 1e-20, 1e-20 };
        if (numFactory == org.ta4j.core.num.DoubleNumFactory.getInstance()) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(measurements).build();
            Num[] noiseValues = Arrays.stream(noise).mapToObj(numFactory::numOf).toArray(Num[]::new);
            KalmanNoiseIndicator dynamicNoise = new KalmanNoiseIndicator(new FixedIndicator<>(series, noiseValues));
            KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series), dynamicNoise,
                    dynamicNoise);
            Assertions.assertTrue(subject.getValue(1).isNaN());
            Assertions.assertEquals(20.0, subject.getValue(2).doubleValue());
            Assertions.assertEquals(26.666666666666667, subject.getValue(3).doubleValue(), 1e-13);
        } else {
            assertJosephReference(measurements, noise, noise);
        }
    }

    @Test
    public void tinyVarianceContinuesAcrossRetainedWindowsAndSerialization() {
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        bounded.setMaximumBarCount(3);
        BarSeries unbounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(bounded), 1e-20, 1e-20);
        KalmanFilterIndicator reference = new KalmanFilterIndicator(new ClosePriceIndicator(unbounded), 1e-20, 1e-20);
        for (int index = 0; index < 8; index++) {
            bounded.barBuilder().closePrice(index * 10).add();
            unbounded.barBuilder().closePrice(index * 10).add();
            Assertions.assertEquals(reference.getValue(index), subject.getValue(index));
        }
        // Reconstruction deliberately starts at the retained head, with no hidden
        // covariance serialized from an earlier evaluation.
        KalmanFilterIndicator fresh = new KalmanFilterIndicator(new ClosePriceIndicator(bounded), 1e-20, 1e-20);
        Indicator<?> descriptorCopy = IndicatorSerialization.fromDescriptor(bounded, subject.toDescriptor());
        Indicator<?> jsonCopy = Indicator.fromJson(bounded, subject.toJson());
        Assertions.assertEquals(subject.toDescriptor(), descriptorCopy.toDescriptor());
        Assertions.assertEquals(subject.toDescriptor(), jsonCopy.toDescriptor());
        for (int index = bounded.getBeginIndex(); index <= bounded.getEndIndex(); index++) {
            Assertions.assertEquals(fresh.getValue(index), descriptorCopy.getValue(index));
            Assertions.assertEquals(fresh.getValue(index), jsonCopy.getValue(index));
        }
    }

    @Test
    public void tinyVarianceWarmupStartsAtFirstUsableMeasurement() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 0, 0, 10).build();
        MockIndicator source = new MockIndicator(series, 2, List.of(NaN.NaN, NaN.NaN, numOf(0), numOf(10)));
        KalmanFilterIndicator subject = new KalmanFilterIndicator(source, 1e-20, 1e-20);

        Assertions.assertEquals(2, subject.getCountOfUnstableBars());
        Assertions.assertTrue(subject.getValue(1).isNaN());
        Assertions.assertEquals(0.0, subject.getValue(2).doubleValue());
        Assertions.assertEquals(6.666666666666667, subject.getValue(3).doubleValue(), 1e-13);
    }

    private void assertJosephReference(double[] measurements, double[] processNoise, double[] measurementNoise) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(measurements).build();
        Num[] processValues = Arrays.stream(processNoise).mapToObj(numFactory::numOf).toArray(Num[]::new);
        Num[] measurementValues = Arrays.stream(measurementNoise).mapToObj(numFactory::numOf).toArray(Num[]::new);
        KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series),
                new KalmanNoiseIndicator(new FixedIndicator<>(series, processValues)),
                new KalmanNoiseIndicator(new FixedIndicator<>(series, measurementValues)));
        MathContext context = new MathContext(80, RoundingMode.HALF_EVEN);
        BigDecimal estimate = referenceValue(series.getBar(0).getClosePrice());
        BigDecimal covariance = BigDecimal.ONE;
        for (int index = 0; index < measurements.length; index++) {
            BigDecimal measurement = referenceValue(series.getBar(index).getClosePrice());
            BigDecimal q = referenceValue(processValues[index]);
            BigDecimal r = referenceValue(measurementValues[index]);
            BigDecimal predicted = covariance.add(q, context);
            BigDecimal gain = predicted.divide(predicted.add(r, context), context);
            estimate = estimate.add(gain.multiply(measurement.subtract(estimate, context), context), context);
            // Joseph form is independent of the production min/max expression.
            BigDecimal gainError = BigDecimal.ONE.subtract(gain, context);
            covariance = gainError.multiply(gainError, context)
                    .multiply(predicted, context)
                    .add(gain.multiply(gain, context).multiply(r, context), context);
            Assertions.assertEquals(estimate.doubleValue(), subject.getValue(index).doubleValue(),
                    1e-12 * Math.max(1, Math.abs(estimate.doubleValue())), "index " + index);
        }
    }

    private static BigDecimal referenceValue(Num value) {
        // Capture the exact binary input for DoubleNum; DecimalNum already owns
        // the decimal input and its factory conversion. Neither is the oracle.
        return value instanceof DoubleNum ? new BigDecimal(value.doubleValue()) : value.bigDecimalValue();
    }

    @Test
    public void testKalmanFilterIndicatorWithDefaultParameters() {
        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(closePrice);

        Assertions.assertEquals(10.0, kalmanIndicator.getValue(0).doubleValue(), 1e-5);
        Assertions.assertEquals(12.61791, kalmanIndicator.getValue(1).doubleValue(), 1e-5);
        Assertions.assertEquals(15.45321, kalmanIndicator.getValue(2).doubleValue(), 1e-5);
        Assertions.assertEquals(17.58865, kalmanIndicator.getValue(3).doubleValue(), 1e-5);
        Assertions.assertEquals(21.29749, kalmanIndicator.getValue(4).doubleValue(), 1e-5);
        Assertions.assertEquals(29.48101, kalmanIndicator.getValue(5).doubleValue(), 1e-5);
    }

    @Test
    public void testKalmanFilterIndicatorWithCustomParameters() {
        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(closePrice, 1e-4, 1e-6);

        Assertions.assertEquals(10.0, kalmanIndicator.getValue(0).doubleValue(), 1e-5);
        Assertions.assertEquals(14.95098, kalmanIndicator.getValue(1).doubleValue(), 1e-5);
        Assertions.assertEquals(19.95049, kalmanIndicator.getValue(2).doubleValue(), 1e-5);
        Assertions.assertEquals(21.97990, kalmanIndicator.getValue(3).doubleValue(), 1e-5);
        Assertions.assertEquals(29.92136, kalmanIndicator.getValue(4).doubleValue(), 1e-5);
        Assertions.assertEquals(49.80313, kalmanIndicator.getValue(5).doubleValue(), 1e-5);
    }

    @Test
    public void testKalmanFilterIndicatorWithNoiseAndOutliers() {
        BarSeries noiseSeries = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10.0, 11.0, 100.0, 13.0, 14.0, 15.0)
                .build();
        Indicator<Num> noiseClosePrice = new ClosePriceIndicator(noiseSeries);

        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(noiseClosePrice, 1e-3, 1e-5);

        Assertions.assertEquals(10.0, kalmanIndicator.getValue(0).doubleValue(), 1e-5);
        Assertions.assertEquals(10.99019, kalmanIndicator.getValue(1).doubleValue(), 1e-5);
        Assertions.assertEquals(99.12727, kalmanIndicator.getValue(2).doubleValue(), 1e-5);
        Assertions.assertEquals(13.84446, kalmanIndicator.getValue(3).doubleValue(), 1e-5);
        Assertions.assertEquals(13.99847, kalmanIndicator.getValue(4).doubleValue(), 1e-5);
        Assertions.assertEquals(14.99018, kalmanIndicator.getValue(5).doubleValue(), 1e-5);
    }

    @Test
    public void testKalmanFilterIndicatorWithSingleBar() {
        BarSeries singleBarSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10.0).build();
        Indicator<Num> singleBarClosePrice = new ClosePriceIndicator(singleBarSeries);

        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(singleBarClosePrice, 1e-3, 1e-5);

        Assertions.assertEquals(10.0, kalmanIndicator.getValue(0).doubleValue(), 1e-5);
    }

    @Test
    public void testKalmanFilterIndicatorWithZeroBarData() {
        BarSeries emptySeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(List.of()).build();
        Indicator<Num> emptySeriesClosePrice = new ClosePriceIndicator(emptySeries);

        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(emptySeriesClosePrice, 1e-3, 1e-5);

        Assertions.assertEquals(NaN.NaN, kalmanIndicator.getValue(0));
    }

    @Test
    public void testUnstableBars() {
        KalmanFilterIndicator kalmanIndicator = new KalmanFilterIndicator(closePrice);
        Assertions.assertEquals(0, kalmanIndicator.getCountOfUnstableBars());
    }

    @Test
    public void dynamicNoiseUsesTheExactSourceIndex() {
        BarSeries series = closePrice.getBarSeries();
        FixedIndicator<Num> processNoise = new FixedIndicator<>(series, numOf(1e-4), numOf(100), numOf(1e-4),
                numOf(1e-4), numOf(1e-4), numOf(1e-4));
        FixedIndicator<Num> measurementNoise = new FixedIndicator<>(series, numOf(1e-3), numOf(1e-3), numOf(1e-3),
                numOf(1e-3), numOf(1e-3), numOf(1e-3));
        KalmanFilterIndicator dynamic = new KalmanFilterIndicator(closePrice, new KalmanNoiseIndicator(processNoise),
                new KalmanNoiseIndicator(measurementNoise));
        KalmanFilterIndicator baseline = new KalmanFilterIndicator(closePrice);

        Assertions.assertEquals(baseline.getValue(0).doubleValue(), dynamic.getValue(0).doubleValue(), 1e-12);
        Assertions.assertTrue(
                dynamic.getValue(1).minus(numOf(15)).abs().isLessThan(baseline.getValue(1).minus(numOf(15)).abs()));
    }

    @Test
    public void rebaselinesRecursiveStateWhenDynamicNoiseRebases() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10, 20, 30, 50, 50, 50, 50, 50)
                .build();
        Indicator<Num> source = new ClosePriceIndicator(series);
        KalmanNoiseIndicator processNoise = new KalmanNoiseIndicator(
                NumericIndicator.of(new StochasticIndicator(source, 3)).plus(1));
        KalmanFilterIndicator subject = new KalmanFilterIndicator(source, processNoise,
                KalmanNoiseIndicator.constant(series, 1));
        subject.getValue(series.getEndIndex());

        series.setMaximumBarCount(5);
        int beginIndex = series.getBeginIndex();
        KalmanNoiseIndicator freshProcessNoise = new KalmanNoiseIndicator(
                NumericIndicator.of(new StochasticIndicator(source, 3)).plus(1));
        KalmanFilterIndicator fresh = new KalmanFilterIndicator(source, freshProcessNoise,
                KalmanNoiseIndicator.constant(series, 1));

        Num expected = fresh.getValue(beginIndex);
        Num actual = subject.getValue(beginIndex);

        Assertions.assertTrue(actual.isEqual(expected), "Cached state must follow rebaselined dynamic noise");
    }

    @Test
    public void invalidDynamicNoiseDoesNotContaminateLaterState() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 20, 30).build();
        Indicator<Num> source = new ClosePriceIndicator(series);
        FixedIndicator<Num> processNoise = new FixedIndicator<>(series, numOf(1e-4), numFactory.zero(), numOf(1e-4));
        KalmanFilterIndicator dynamic = new KalmanFilterIndicator(source, new KalmanNoiseIndicator(processNoise),
                KalmanNoiseIndicator.constant(series, 1e-3));

        Assertions.assertTrue(dynamic.getValue(1).isNaN());

        BarSeries comparisonSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 30).build();
        KalmanFilterIndicator comparison = new KalmanFilterIndicator(new ClosePriceIndicator(comparisonSeries));
        Assertions.assertEquals(comparison.getValue(1).doubleValue(), dynamic.getValue(2).doubleValue(), 1e-12);
    }

    @Test
    public void unavailableNoisePrefixMatchesValidHistoryForBothNoiseInputs() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10, 20, 100, 101, 102)
                .build();
        BarSeries comparisonSeries = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 101, 102)
                .build();
        KalmanFilterIndicator comparison = new KalmanFilterIndicator(new ClosePriceIndicator(comparisonSeries), 0.01,
                1);
        for (boolean delayedProcessNoise : new boolean[] { true, false }) {
            Num noise = numOf(delayedProcessNoise ? 0.01 : 1);
            KalmanNoiseIndicator delayed = new KalmanNoiseIndicator(
                    new FixedIndicator<>(series, NaN.NaN, numFactory.zero(), noise, noise, noise));
            KalmanNoiseIndicator processNoise = delayedProcessNoise ? delayed
                    : KalmanNoiseIndicator.constant(series, 0.01);
            KalmanNoiseIndicator measurementNoise = delayedProcessNoise ? KalmanNoiseIndicator.constant(series, 1)
                    : delayed;
            KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series), processNoise,
                    measurementNoise);

            // A cold tail read must also initialize from the first usable observation.
            subject.getValue(series.getEndIndex());
            Assertions.assertTrue(subject.getValue(0).isNaN());
            Assertions.assertTrue(subject.getValue(1).isNaN());
            Assertions.assertEquals(numOf(100), subject.getValue(2));
            for (int index = series.getEndIndex(); index >= 2; index--) {
                Assertions.assertEquals(comparison.getValue(index - 2), subject.getValue(index));
            }
        }
    }

    @Test
    public void unavailableNoiseAtRetainedHeadDoesNotSeedFromZero() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 100, 110).build();
        series.setMaximumBarCount(4);
        KalmanNoiseIndicator processNoise = new KalmanNoiseIndicator(new FixedIndicator<>(series, numOf(0.01),
                numOf(0.01), NaN.NaN, numFactory.zero(), numOf(0.01), numOf(0.01)));
        KalmanFilterIndicator subject = new KalmanFilterIndicator(new ClosePriceIndicator(series), processNoise,
                KalmanNoiseIndicator.constant(series, 1));
        BarSeries comparisonSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 110).build();
        KalmanFilterIndicator comparison = new KalmanFilterIndicator(new ClosePriceIndicator(comparisonSeries), 0.01,
                1);

        Assertions.assertEquals(comparison.getValue(1), subject.getValue(5));
        Assertions.assertTrue(subject.getValue(series.getBeginIndex()).isNaN());
        Assertions.assertTrue(subject.getValue(3).isNaN());
        Assertions.assertEquals(numOf(100), subject.getValue(4));
    }

    @Test
    public void arithmeticOverflowDoesNotPermanentlyPoisonLaterState() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 0, 0).build();
        FixedIndicator<Num> source = new FixedIndicator<>(series, numOf(Double.MAX_VALUE), numOf(-Double.MAX_VALUE),
                numOf(10));
        KalmanFilterIndicator filter = new KalmanFilterIndicator(source);

        if (numFactory == org.ta4j.core.num.DoubleNumFactory.getInstance()) {
            Assertions.assertTrue(filter.getValue(1).isNaN());
            BarSeries comparisonSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10).build();
            KalmanFilterIndicator comparison = new KalmanFilterIndicator(new ClosePriceIndicator(comparisonSeries));
            Assertions.assertEquals(comparison.getValue(0), filter.getValue(2));
        } else {
            Assertions.assertTrue(Num.isFinite(filter.getValue(1)));
            Assertions.assertTrue(Num.isFinite(filter.getValue(2)));
        }
    }

    @Test
    public void rejectsInvalidStaticNoiseAndDifferentSeries() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new KalmanFilterIndicator(closePrice, 0, 1e-3));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new KalmanFilterIndicator(closePrice, 1e-4, -1));

        BarSeries otherSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        KalmanNoiseIndicator otherNoise = KalmanNoiseIndicator.constant(otherSeries, 1e-4);
        Assertions.assertThrows(IllegalArgumentException.class, () -> new KalmanFilterIndicator(closePrice, otherNoise,
                KalmanNoiseIndicator.constant(closePrice.getBarSeries(), 1e-3)));
    }

    @Test
    public void dynamicDescriptorAndJsonRoundTrip() {
        BarSeries series = closePrice.getBarSeries();
        KalmanFilterIndicator original = new KalmanFilterIndicator(closePrice,
                KalmanNoiseIndicator.constant(series, 1e-4), KalmanNoiseIndicator.constant(series, 1e-3));

        Indicator<?> descriptorCopy = IndicatorSerialization.fromDescriptor(series, original.toDescriptor());
        Indicator<?> jsonCopy = Indicator.fromJson(series, original.toJson());

        Assertions.assertEquals(original.toDescriptor(), descriptorCopy.toDescriptor());
        Assertions.assertEquals(original.toDescriptor(), jsonCopy.toDescriptor());
        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            Assertions.assertEquals(original.getValue(i), descriptorCopy.getValue(i));
            Assertions.assertEquals(original.getValue(i), jsonCopy.getValue(i));
        }
    }

    @Test
    public void legacyNumericNoiseDescriptorRemainsReadable() {
        ComponentDescriptor legacyDescriptor = ComponentDescriptor.builder()
                .withType("KalmanFilterIndicator")
                .withParameters(java.util.Map.of("processNoise", "0.0001", "measurementNoise", "0.001"))
                .addComponent(closePrice.toDescriptor())
                .build();

        Indicator<?> restored = IndicatorSerialization.fromDescriptor(closePrice.getBarSeries(), legacyDescriptor);
        KalmanFilterIndicator expected = new KalmanFilterIndicator(closePrice);

        Assertions.assertTrue(restored instanceof KalmanFilterIndicator);
        for (int i = closePrice.getBarSeries().getBeginIndex(); i <= closePrice.getBarSeries().getEndIndex(); i++) {
            Assertions.assertEquals(expected.getValue(i), restored.getValue(i));
        }
    }

    @Test
    public void testKalmanFilterIndicatorWithUnderlyingNaNValues() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                .build();
        MockIndicator mockRsi = new MockIndicator(series, 3, Arrays.asList(NaN.NaN, NaN.NaN, NaN.NaN, numOf(50),
                numOf(60), numOf(70), numOf(80), numOf(90), numOf(90), numOf(90)));

        KalmanFilterIndicator kalmanFilterIndicator = new KalmanFilterIndicator(mockRsi);

        Assertions.assertEquals(3, kalmanFilterIndicator.getCountOfUnstableBars());
        Assertions.assertEquals(NaN.NaN, kalmanFilterIndicator.getValue(0));
        Assertions.assertEquals(NaN.NaN, kalmanFilterIndicator.getValue(1));
        Assertions.assertEquals(NaN.NaN, kalmanFilterIndicator.getValue(2));
        Assertions.assertEquals(numOf(50), kalmanFilterIndicator.getValue(3));

        // An unavailable prefix must not alter the valid suffix's initialization.
        BarSeries comparisonSeries = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(50, 60, 70, 80, 90, 90, 90)
                .build();
        KalmanFilterIndicator comparison = new KalmanFilterIndicator(new ClosePriceIndicator(comparisonSeries));
        for (int index = 3; index <= series.getEndIndex(); index++) {
            Assertions.assertEquals(comparison.getValue(index - 3), kalmanFilterIndicator.getValue(index));
        }
    }

    @Test
    public void highWatermarkThenReverseAccessDoesNotReplaySourceHistory() {
        int barCount = 256;
        double[] data = new double[barCount];
        for (int i = 0; i < barCount; i++) {
            data[i] = 100 + i;
        }
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(data).build();
        CountingIndicator source = CountingIndicator.delegate(new ClosePriceIndicator(series));
        KalmanFilterIndicator kalmanFilterIndicator = new KalmanFilterIndicator(source);

        kalmanFilterIndicator.getValue(barCount - 1);
        for (int i = barCount - 2; i >= 0; i--) {
            kalmanFilterIndicator.getValue(i);
        }

        Assertions.assertTrue(source.readCount() <= barCount + 2L,
                "High-watermark then reverse reads should reuse cached Kalman state");
    }

}
