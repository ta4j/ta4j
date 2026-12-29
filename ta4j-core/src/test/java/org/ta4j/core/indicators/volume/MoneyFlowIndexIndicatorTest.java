/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class MoneyFlowIndexIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public MoneyFlowIndexIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void givenBarCount_whenGetValueForIndexWithinBarCount_thenReturnNaN() {
        var series = new MockBarSeriesBuilder().build();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(0).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(9).closePrice(9).highPrice(9).lowPrice(9).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();

        var mfi = new MoneyFlowIndexIndicator(series, 5);

        assertTrue(mfi.getValue(0).isNaN());
        assertTrue(mfi.getValue(1).isNaN());
        assertTrue(mfi.getValue(2).isNaN());
        assertTrue(mfi.getValue(3).isNaN());
        assertTrue(mfi.getValue(4).isNaN());
        assertFalse(mfi.getValue(5).isNaN());
    }

    @Test
    public void givenBarCountOf1_whenGetValue_thenReturnBoundsOrMidpoint() {
        var series = new MockBarSeriesBuilder().build();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(0).add();
        series.barBuilder().openPrice(9).closePrice(9).highPrice(9).lowPrice(9).volume(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();
        series.barBuilder().openPrice(12).closePrice(12).highPrice(12).lowPrice(12).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();

        var mfi = new MoneyFlowIndexIndicator(series, 1);

        assertTrue(mfi.getValue(0).isNaN());
        assertNumEquals(0, mfi.getValue(1));
        assertNumEquals(100, mfi.getValue(2));
        assertNumEquals(100, mfi.getValue(3));
        assertNumEquals(100, mfi.getValue(4));
        assertNumEquals(0, mfi.getValue(5));
        assertNumEquals(50, mfi.getValue(6));
    }

    @Test
    public void givenBarCountOf3_whenGetValue_thenReturnCorrectValue() {
        var series = new MockBarSeriesBuilder().build();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(0).add();
        series.barBuilder().openPrice(9).closePrice(9).highPrice(9).lowPrice(9).volume(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();
        series.barBuilder().openPrice(12).closePrice(12).highPrice(12).lowPrice(12).volume(10).add();
        series.barBuilder().openPrice(11).closePrice(11).highPrice(11).lowPrice(11).volume(10).add();
        series.barBuilder().openPrice(12).closePrice(12).highPrice(12).lowPrice(12).volume(10).add();
        series.barBuilder().openPrice(9).closePrice(9).highPrice(9).lowPrice(9).volume(10).add();

        var mfi = new MoneyFlowIndexIndicator(series, 3);

        assertTrue(mfi.getValue(0).isNaN());
        assertTrue(mfi.getValue(1).isNaN());
        assertTrue(mfi.getValue(2).isNaN());
        assertNumEquals(70, mfi.getValue(3));
        assertNumEquals(100, mfi.getValue(4));
        assertNumEquals(67.64705882352942, mfi.getValue(5));
        assertNumEquals(68.57142857142857, mfi.getValue(6));
        assertNumEquals(37.5, mfi.getValue(7));
    }

    @Test
    public void givenMoneyFlowsBelowOne_whenGetValue_thenReturnSameValueAsForLargerVolumes() {
        // money flows of the last three bars: +0.4, -0.3, +0.5
        assertNumEquals(75.0, lastValueWithVolume(10));
        // the same bars with the volume in a unit that is 1000 times smaller
        assertNumEquals(75.0, lastValueWithVolume(10_000));
    }

    @Test
    public void givenMoneyFlowsNearDoubleRange_whenGetValue_thenDoNotOverflow() {
        // 100 * positive overflows, positive + negative does not
        assertNumEquals(200.0 / 3, valueForDoubleMoneyFlows(2e306, 1e306));
        assertNumEquals(100.0 / 3, valueForDoubleMoneyFlows(1e306, 2e306));
        // positive + negative overflows as well
        assertNumEquals(50, valueForDoubleMoneyFlows(1e308, 1e308));
        assertNumEquals(60, valueForDoubleMoneyFlows(1.5e308, 1e308));
        assertNumEquals(40, valueForDoubleMoneyFlows(1e308, 1.5e308));
        assertNumEquals(100, valueForDoubleMoneyFlows(1e308, 0));
        assertNumEquals(0, valueForDoubleMoneyFlows(0, 1e308));
    }

    private static Num valueForDoubleMoneyFlows(double positive, double negative) {
        var series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        series.barBuilder().openPrice(1).closePrice(1).highPrice(1).lowPrice(1).volume(0).add();
        // typical price 2 after 1, then 1 after 2
        series.barBuilder().openPrice(2).closePrice(2).highPrice(2).lowPrice(2).volume(positive / 2).add();
        series.barBuilder().openPrice(1).closePrice(1).highPrice(1).lowPrice(1).volume(negative).add();
        return new MoneyFlowIndexIndicator(series, 2).getValue(2);
    }

    private Num lastValueWithVolume(int volume) {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (double price : new double[] { 0.03, 0.04, 0.03, 0.05 }) {
            series.barBuilder()
                    .openPrice(price)
                    .closePrice(price)
                    .highPrice(price)
                    .lowPrice(price)
                    .volume(volume)
                    .add();
        }
        return new MoneyFlowIndexIndicator(series, 3).getValue(3);
    }
}
