/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.ta4j.core.TestUtils.assertNumEquals;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class IIIIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {
    public IIIIndicatorTest(NumFactory numFunction) {
        super(numFunction);
    }

    @Test
    public void intradayIntensityIndex() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        // 2-2 * 200 / 4
        series.barBuilder().openPrice(8d).closePrice(10d).highPrice(12d).lowPrice(8d).volume(200d).add();
        // 1-2 * 100 / 3
        series.barBuilder().openPrice(7d).closePrice(8d).highPrice(10d).lowPrice(7d).volume(100d).add();
        // 3-6 * 300 / 9
        series.barBuilder().openPrice(6d).closePrice(9d).highPrice(15d).lowPrice(6d).volume(300d).add();
        // 15-20 * 50 / 35
        series.barBuilder().openPrice(5d).closePrice(20d).highPrice(40d).lowPrice(5d).volume(50d).add();
        // 27-0 * 600 / 27
        series.barBuilder().openPrice(3d).closePrice(30d).highPrice(30d).lowPrice(3d).volume(600d).add();

        var iiiIndicator = new IIIIndicator(series);
        assertNumEquals(0, iiiIndicator.getValue(0));
        assertNumEquals((2 * 8d - 10d - 7d) / (10d - 7d) * 100d, iiiIndicator.getValue(1));
        assertNumEquals((2 * 9d - 15d - 6d) / (15d - 6d) * 300d, iiiIndicator.getValue(2));
        assertNumEquals((2 * 20d - 40d - 5d) / (40d - 5d) * 50d, iiiIndicator.getValue(3));
        assertNumEquals((2 * 30d - 30d - 3d) / (30d - 3d) * 600d, iiiIndicator.getValue(4));
    }

    @Test
    public void barWithoutRangeOrVolumeHasNoIntensity() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().openPrice(10d).closePrice(10d).highPrice(10d).lowPrice(10d).volume(200d).add();
        series.barBuilder().openPrice(10d).closePrice(10d).highPrice(10d).lowPrice(10d).volume(200d).add();
        series.barBuilder().openPrice(10d).closePrice(12d).highPrice(12d).lowPrice(8d).volume(0d).add();

        IIIIndicator iiiIndicator = new IIIIndicator(series);

        assertNumEquals(0, iiiIndicator.getValue(1));
        assertNumEquals(0, iiiIndicator.getValue(2));
    }

    @Test
    public void intensityGrowsWithVolume() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().openPrice(10d).closePrice(10d).highPrice(10d).lowPrice(10d).volume(100d).add();
        series.barBuilder().openPrice(9d).closePrice(11d).highPrice(12d).lowPrice(8d).volume(100d).add();
        series.barBuilder().openPrice(9d).closePrice(11d).highPrice(12d).lowPrice(8d).volume(1000d).add();

        IIIIndicator iiiIndicator = new IIIIndicator(series);

        assertNumEquals(50, iiiIndicator.getValue(1));
        assertNumEquals(500, iiiIndicator.getValue(2));
    }

    @Test
    public void firstBarHasItsOwnIntensity() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().openPrice(9d).closePrice(11d).highPrice(12d).lowPrice(8d).volume(100d).add();

        assertNumEquals(50, new IIIIndicator(series).getValue(0));
    }

    @Test
    public void firstRetainedBarKeepsItsIntensity() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().openPrice(10d).closePrice(10d).highPrice(10d).lowPrice(10d).volume(100d).add();
        series.barBuilder().openPrice(9d).closePrice(11d).highPrice(12d).lowPrice(8d).volume(100d).add();
        series.barBuilder().openPrice(9d).closePrice(9d).highPrice(12d).lowPrice(8d).volume(100d).add();
        IIIIndicator evaluatedBefore = new IIIIndicator(series);
        assertNumEquals(50, evaluatedBefore.getValue(1));

        series.setMaximumBarCount(2);

        assertEquals(1, series.getBeginIndex());
        assertNumEquals(50, evaluatedBefore.getValue(1));
        assertNumEquals(50, new IIIIndicator(series).getValue(1));
    }
}
