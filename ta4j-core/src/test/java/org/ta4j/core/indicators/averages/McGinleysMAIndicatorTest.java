/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.averages;

import static org.ta4j.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.CsvTestUtils;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.StochasticIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class McGinleysMAIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public McGinleysMAIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void mcginleysIndicatorTest() {

        MockIndicator mock = CsvTestUtils.getCsvFile(McGinleysMAIndicatorTest.class, "McGinley.csv", numFactory);

        BarSeries barSeries = mock.getBarSeries();

        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(barSeries), 14);

        for (int i = 1; i < barSeries.getBarCount(); i++) {

            Num expected = mock.getValue(i);
            Num value = mcg.getValue(i);

            assertNumEquals(expected.doubleValue(), value);
        }
    }

    @Test
    public void speedRatioUsesFourthPowerOfPriceRatio() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 20).build();
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(series), 2);

        assertNumEquals(10, mcg.getValue(0));
        // 10 + (20 - 10) / (2 * (20 / 10)^4) = 10 + 10 / 32
        assertNumEquals(10.3125, mcg.getValue(1));
    }

    @Test
    public void returnsNaNWhenTheSpeedRatioNeedsRounding() {
        BarSeries strict = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.UNNECESSARY)))
                .withData(396, 792)
                .build();
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(strict), 99);

        assertNumEquals(396, mcg.getValue(0));
        // 99 * (792 / 396)^4 = 1584 needs a fourth digit
        assertSame(NaN.NaN, mcg.getValue(1));
    }

    @Test
    public void returnsNaNWhenTheValueOverflows() {
        BarSeries doubles = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(Double.MAX_VALUE, -Double.MAX_VALUE)
                .build();
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(doubles), 1);

        // The price change -2 * Double.MAX_VALUE overflows to negative infinity as a
        // double
        assertSame(NaN.NaN, mcg.getValue(1));
    }

    @Test
    public void returnsNaNWhenTheSpeedRatioOverflows() {
        BarSeries doubles = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 1e80)
                .build();
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(doubles), 2);

        // (1e80 / 1)^4 overflows, and dividing by it would leave the average at 1
        assertSame(NaN.NaN, mcg.getValue(1));

        BarSeries finite = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(10, 20)
                .build();
        assertNumEquals(10.3125, new MCGinleyMAIndicator(new ClosePriceIndicator(finite), 2).getValue(1));
    }

    @Test
    public void returnsNaNWhenTheBarCountNeedsRounding() {
        BarSeries strict = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(3, RoundingMode.UNNECESSARY)))
                .withData(10, 10)
                .build();
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(new ClosePriceIndicator(strict), 1234);

        assertNumEquals(10, mcg.getValue(0));
        // 1234 needs a fourth digit
        assertSame(NaN.NaN, mcg.getValue(1));
    }

    @Test
    public void headAdvanceReanchorsRecursionAtFirstRetainedBar() {
        // McGinley recurses into index - 1, so when the recursion is severed by
        // a head advance it must re-anchor at the first retained bar instead of
        // walking back to the removed index 0. The stochastic source drops its
        // whole cache on the advance (zero range at the retained head), so the
        // new seed is its zero value at index 3. The division by a zero
        // previous average is undefined, so the next value is NaN rather than a
        // stale cached NaN from the pre-advance chain.
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (double close : new double[] { 10, 20, 30, 40, 40, 40, 40, 40 }) {
            series.barBuilder().openPrice(close).closePrice(close).highPrice(close).lowPrice(close).add();
        }
        StochasticIndicator stochastic = new StochasticIndicator(new ClosePriceIndicator(series), 3);
        MCGinleyMAIndicator mcg = new MCGinleyMAIndicator(stochastic, 2);
        mcg.getValue(7); // NaN chain before the advance

        series.setMaximumBarCount(5);
        assertEquals(3, series.getBeginIndex());

        // The re-anchored recursion seeds at the first retained source value
        // (the flat retained window leaves a zero stochastic range) and then
        // recurses forward into an undefined 0 / 0 ratio. The pre-fix chain
        // kept serving the stale NaN cached for index 3 before the advance,
        // and walking past index 0 after a full eviction raised an error.
        assertNumEquals(0, mcg.getValue(3));
        assertTrue(Num.isNaNOrNull(mcg.getValue(4)));
    }
}
