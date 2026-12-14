/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.averages;

import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.serializationSeries;
import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.stableIndexes;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.TestUtils.*;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.CsvTestUtils;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class VIDYAIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public VIDYAIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void vidyaIndicatorTest() {

        MockIndicator mock = CsvTestUtils.getCsvFile(VIDYAIndicatorTest.class, "VIDYA.csv", numFactory);

        BarSeries barSeries = mock.getBarSeries();

        VIDYAIndicator vidya = new VIDYAIndicator(new ClosePriceIndicator(barSeries), 9, 20);

        for (int i = 0; i < barSeries.getBarCount(); i++) {
            Num expected = mock.getValue(i);
            Num value = vidya.getValue(i);

            assertNumEquals(expected.doubleValue(), value);
        }
    }

    @Test
    public void scalesCmoByVidyaPeriodSmoothingFactor() {
        // A rising series keeps |CMO| at 100, so VIDYA reduces to an EMA with
        // alpha = 2 / (vidyaPeriod + 1) = 0.5, seeded at the first close
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10, 11, 12, 13, 14, 15, 16, 17)
                .build();
        VIDYAIndicator vidya = new VIDYAIndicator(new ClosePriceIndicator(series), 3, 3);

        double[] expected = { 10, 10.5, 11.25, 12.125, 13.0625, 14.03125, 15.015625, 16.0078125 };
        for (int i = 0; i < expected.length; i++) {
            assertNumEquals(expected[i], vidya.getValue(i));
        }
    }

    @Test
    public void rejectsVidyaPeriodBelowOne() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 11, 12).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);

        assertThrows(IllegalArgumentException.class, () -> new VIDYAIndicator(close, 3, 0));
        assertThrows(IllegalArgumentException.class, () -> new VIDYAIndicator(close, 3, -1));
    }

    @Test
    public void returnsNaNWhenTheSmoothingFactorNeedsRounding() {
        BarSeries strict = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(16, RoundingMode.UNNECESSARY)))
                .withData(10, 11)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(strict);

        // 2 / (2 + 1) cannot be represented without rounding
        assertSame(NaN.NaN, new VIDYAIndicator(close, 3, 2).getValue(1));
        // 2 / (3 + 1) = 0.5 can: 10 + 0.5 * (11 - 10)
        assertNumEquals(10.5, new VIDYAIndicator(close, 3, 3).getValue(1));
    }

    @Test
    public void returnsNaNWhenTheValueOverflows() {
        double big = 0.9 * Double.MAX_VALUE;
        BarSeries doubles = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(-big, 0, big)
                .build();
        VIDYAIndicator vidya = new VIDYAIndicator(new ClosePriceIndicator(doubles), 1, 1000);

        // Each one-bar change fits in a double, so the CMO is 100, but the slow
        // average is still near -big and big minus it overflows to infinity
        assertSame(NaN.NaN, vidya.getValue(2));
    }

    @Test
    public void returnsNaNWhenTheCmoNeedsRounding() {
        BarSeries unlimited = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .withData(10, 12, 11)
                .build();
        VIDYAIndicator vidya = new VIDYAIndicator(new ClosePriceIndicator(unlimited), 2, 3);

        // The CMO at bar 2 is 100 * (2 - 1) / (2 + 1), which has no exact decimal value
        assertSame(NaN.NaN, vidya.getValue(2));
    }

    @Test
    public void restartsFromThePriceAfterABarWithoutAValue() {
        BarSeries strict = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY)))
                .withData(10, 11, 9.5)
                .build();
        VIDYAIndicator vidya = new VIDYAIndicator(new ClosePriceIndicator(strict), 1, 3);

        // 10 + 0.5 * (11 - 10) = 10.5 needs three digits
        assertSame(NaN.NaN, vidya.getValue(1));
        // The next bar restarts from its price, as EMA does
        assertNumEquals(9.5, vidya.getValue(2));
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries series = serializationSeries(numFactory);
        ClosePriceIndicator close = new ClosePriceIndicator(series);

        return List.of(serializationFixture(series, new VIDYAIndicator(close, 5, 6), stableIndexes(series)));
    }

}
