/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;
import static org.ta4j.core.num.NaN.NaN;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class MutualInformationIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public MutualInformationIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void returnsNaturalLogTwoForPerfectBinaryDependence() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 0, 1, 1).build();
        Indicator<Num> first = indicator(series, 0, 0, 1, 1);
        Indicator<Num> second = indicator(series, 0, 0, 1, 1);
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 4, 2);

        assertTrue(mutualInformation.getValue(2).isNaN());
        assertNumEquals(numOf(Math.log(2.0)), mutualInformation.getValue(3), 1.0e-12);
        assertEquals(3, mutualInformation.getCountOfUnstableBars());
    }

    @Test
    public void largeBinCountsStoreOnlyOccupiedBins() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        Indicator<Num> first = indicator(series, 1, 2, 3, 4, 5);
        Indicator<Num> second = indicator(series, 5, 3, 1, 4, 2);

        // A dense histogram would need Integer.MAX_VALUE^2 joint cells here.
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 5,
                Integer.MAX_VALUE);

        assertNumEquals(numOf(Math.log(5.0)), mutualInformation.getValue(4), 1.0e-12);
    }

    @Test
    public void clampsLargeRoundedBinCoordinatesBeforeNarrowing() {
        NumFactory factory = DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).withData(0, 0, 1, 1).build();
        Indicator<Num> first = indicator(factory, series, "0", "0", "1", "1");
        Indicator<Num> second = indicator(factory, series, "0", "0", "1", "1");
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 4,
                Integer.MAX_VALUE);
        Num[] values = { factory.zero(), factory.one() };
        MutualInformationIndicator.BinMapper mapper = MutualInformationIndicator.BinMapper.from(values, values.length,
                Integer.MAX_VALUE);

        assertEquals(0, mapper.bin(values[0]));
        assertEquals(Integer.MAX_VALUE - 1, mapper.bin(values[1]));
        assertNumEquals(factory.numOf("0.693"), mutualInformation.getValue(3), 0.002);
    }

    @Test
    public void clampsMixedPrecisionInteriorCoordinateBeforeNarrowing() {
        NumFactory factory = DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.HALF_UP));
        NumFactory preciseFactory = DecimalNumFactory.getInstance(new MathContext(10, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).withData(0, 0, 1).build();
        Indicator<Num> first = new MockIndicator(series,
                List.of(factory.zero(), preciseFactory.numOf("0.999"), factory.one()));
        Indicator<Num> second = indicator(factory, series, "0", "1", "1");
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 3,
                Integer.MAX_VALUE);

        assertNumEquals(factory.numOf("0.637"), mutualInformation.getValue(2), 0.003);
    }

    @Test
    public void preservesDistinctBinsWhenBinCountRoundsDown() {
        NumFactory factory = DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).withData(0, 1, 1).build();
        Indicator<Num> first = indicator(factory, series, "0", "1.25", "1.26");
        Indicator<Num> second = indicator(factory, series, "0", "1.25", "1.26");
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 3, 1234);

        assertNumEquals(factory.numOf("1.10"), mutualInformation.getValue(2), 0.02);
    }

    @Test
    public void mapsMaximumToLastBinWhenRoundedWidthIsTooWide() {
        NumFactory factory = DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.HALF_UP));
        Num[] values = { factory.zero(), factory.numOf("2.23") };
        MutualInformationIndicator.BinMapper mapper = MutualInformationIndicator.BinMapper.from(values, values.length,
                Integer.MAX_VALUE);

        assertEquals(0, mapper.bin(values[0]));
        assertEquals(Integer.MAX_VALUE - 1, mapper.bin(values[1]));
    }

    @Test
    public void clampsSinglePrecisionCoordinateAtBinCount() {
        float interior = Math.scalb(Float.MIN_VALUE, 31);
        Num[] values = { FloatNum.valueOf(0f), FloatNum.valueOf(interior), FloatNum.valueOf(Math.nextUp(interior)) };
        MutualInformationIndicator.BinMapper mapper = MutualInformationIndicator.BinMapper.from(values, values.length,
                Integer.MAX_VALUE);

        assertEquals(0, mapper.bin(values[0]));
        assertEquals(Integer.MAX_VALUE - 1, mapper.bin(values[1]));
        assertEquals(Integer.MAX_VALUE - 1, mapper.bin(values[2]));
    }

    @Test
    public void returnsZeroForIndependentBinarySamples() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 0, 1, 1).build();
        Indicator<Num> first = indicator(series, 0, 0, 1, 1);
        Indicator<Num> second = indicator(series, 0, 1, 0, 1);
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 4, 2);

        assertNumEquals(0, mutualInformation.getValue(3));
    }

    @Test
    public void returnsZeroWhenOneSeriesIsConstant() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 1, 1, 1).build();
        Indicator<Num> constant = indicator(series, 1, 1, 1, 1);
        Indicator<Num> changing = indicator(series, 1, 2, 3, 4);
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(constant, changing, 4, 2);

        assertNumEquals(0, mutualInformation.getValue(3));
    }

    @Test
    public void returnsNaNWhenBinWidthUnderflows() {
        NumFactory doubleFactory = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubleFactory).withData(1, 2, 3, 4).build();
        List<Num> tiny = java.util.stream.Stream.of(0d, Double.MIN_VALUE, 0d, Double.MIN_VALUE)
                .map(doubleFactory::numOf)
                .toList();
        Indicator<Num> first = new MockIndicator(series, tiny);
        Indicator<Num> second = new MockIndicator(series, tiny);
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 4, 2);

        assertTrue(mutualInformation.getValue(3).isNaN());
    }

    @Test
    public void nonTerminatingBinWidthReturnsNaN() {
        // (1 - 0) / 3 has no exact decimal expansion
        assertSame(NaN, unlimitedMutualInformation(4, 3, "0", "1", "0", "1").getValue(3));
    }

    @Test
    public void nonTerminatingBinCoordinateReturnsNaN() {
        // the width 3 / 2 = 1.5 is exact, but the coordinate of 1 is 1 / 1.5
        assertSame(NaN, unlimitedMutualInformation(3, 2, "0", "1", "3").getValue(2));
    }

    @Test
    public void nonTerminatingProbabilityReturnsNaN() {
        // the width and coordinates are exact, but two of three samples share a bin
        assertSame(NaN, unlimitedMutualInformation(3, 2, "0", "0", "1").getValue(2));
    }

    @Test
    public void unlimitedPrecisionLogarithmReturnsNaNOnlyWhenItWouldRound() {
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(unlimited).withData(0, 0, 1, 1).build();
        Indicator<Num> binary = indicator(unlimited, series, "0", "0", "1", "1");
        Indicator<Num> alternating = indicator(unlimited, series, "0", "1", "0", "1");

        // every probability ratio is exactly 1, so ln(1) = 0 needs no rounding
        assertNumEquals(0, new MutualInformationIndicator(binary, alternating, 4, 2).getValue(3));
        // the probabilities are exact, but ln(2) has no exact decimal expansion
        assertSame(NaN, new MutualInformationIndicator(binary, binary, 4, 2).getValue(3));
    }

    @Test
    public void preservesDecimalBinBoundariesBelowDoubleResolution() {
        NumFactory decimalFactory = DecimalNumFactory.getInstance(40);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(decimalFactory).withData(1, 2, 3, 4).build();
        Indicator<Num> first = indicator(decimalFactory, series, "1.00000000000000000001", "1.00000000000000000001",
                "1.00000000000000000004", "1.00000000000000000004");
        Indicator<Num> second = indicator(decimalFactory, series, "0", "0", "1", "1");
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(first, second, 4, 2);

        assertNumEquals(decimalFactory.two().log(), mutualInformation.getValue(3), 1.0e-12);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void serializesAndRestoresFromJson() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator average = new SMAIndicator(close, 2);
        MutualInformationIndicator mutualInformation = new MutualInformationIndicator(close, average, 4, 3);

        Indicator<Num> restored = (Indicator<Num>) Indicator.fromJson(series, mutualInformation.toJson());

        assertTrue(restored instanceof MutualInformationIndicator);
        assertNumEquals(mutualInformation.getValue(4), restored.getValue(4), 1.0e-12);
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        Indicator<Num> indicator = indicator(series, 1, 2);

        assertThrows(IllegalArgumentException.class, () -> new MutualInformationIndicator(indicator, indicator, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new MutualInformationIndicator(indicator, indicator, 2, 1));
    }

    private MutualInformationIndicator unlimitedMutualInformation(int barCount, int binCount, String... values) {
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(unlimited)
                .withData(java.util.Arrays.stream(values).mapToDouble(Double::parseDouble).toArray())
                .build();
        return new MutualInformationIndicator(indicator(unlimited, series, values),
                indicator(unlimited, series, values), barCount, binCount);
    }

    private Indicator<Num> indicator(BarSeries series, Number... values) {
        List<Num> nums = java.util.Arrays.stream(values).map(numFactory::numOf).toList();
        return new MockIndicator(series, nums);
    }

    private Indicator<Num> indicator(NumFactory factory, BarSeries series, String... values) {
        List<Num> nums = java.util.Arrays.stream(values).map(factory::numOf).toList();
        return new MockIndicator(series, nums);
    }
}
