/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.TypicalPriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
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

    @Test
    public void givenDirectionalDoubleSumBeyondRange_whenGetValue_thenReturnShare() {
        double[] prices = { 1, 2, 3, 2, 3, 4, 3, 4 };
        double[] volumes = { 0, 8e307, 5e307, 1e307, 5e307, 4e307, 5e307, 4e307 };
        var series = doubleSeries(prices, volumes);
        var mfi = new MoneyFlowIndexIndicator(series, 4);
        for (int i = 4; i < prices.length; i++) {
            assertEquals(exactValue(series, 4, i), mfi.getValue(i).doubleValue(), 1e-10);
        }
    }

    @Test
    public void givenDoubleFlowsOfVeryDifferentSize_whenLargeFlowLeavesWindow_thenKeepSmallFlows() {
        assertLastDoubleValue(100, new double[] { 5, 4, 3, 2, 2, 2, 3 },
                new double[] { 0, 1e9, 333.3, 1e-4, 5, 5, 1e-7 });
        assertLastDoubleValue(50, new double[] { 5, 4, 3, 2, 2, 2, 2 }, new double[] { 0, 1e9, 333.3, 1e-4, 5, 5, 5 });
        assertLastDoubleValue(50, new double[] { 5, 4, 3, 2, 2, 3 }, new double[] { 0, 1e9, 333.3, 1e-4, 5, 2e-4 / 3 });
    }

    @Test
    public void givenRoundedDecimalFlowsOfVeryDifferentSize_whenLargeFlowLeavesWindow_thenKeepSmallFlows() {
        var numFactory = DecimalNumFactory.getInstance(new MathContext(16, RoundingMode.HALF_UP));
        double[] volumes = { 0, 1e12, 33333.3, 0.00500005, 5, 5, 1e-7 };
        assertLastValue(100, series(numFactory, new double[] { 5, 4, 3, 2, 2, 2, 3 }, volumes));
        assertLastValue(50, series(numFactory, new double[] { 5, 4, 3, 2, 2, 2, 2 }, volumes));
    }

    @Test
    public void givenDecimalSeries_whenReadInAnyOrder_thenReturnSameValueAsExactSum() {
        for (int precision : new int[] { 16, 32 }) {
            var random = new Random(precision);
            var series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(precision)).build();
            for (int i = 0; i < 200; i++) {
                addBar(series, 1 + random.nextInt(5), randomVolume(random));
            }
            for (int barCount : new int[] { 1, 2, 3, 14, 50 }) {
                var forward = new MoneyFlowIndexIndicator(series, barCount);
                var backward = new MoneyFlowIndexIndicator(series, barCount);
                for (int i = 199; i >= 0; i--) {
                    backward.getValue(i);
                }
                for (int i = 0; i < 200; i++) {
                    Num value = forward.getValue(i);
                    if (i < barCount) {
                        assertTrue(value.isNaN());
                    } else {
                        assertEquals(value, backward.getValue(i));
                        assertEquals(exactValue(series, barCount, i), value.doubleValue(), 1e-10);
                    }
                }
            }
        }
    }

    @Test
    public void givenDoubleSeries_whenReadInAnyOrder_thenReturnSameValueAsExactSum() {
        var random = new Random(1858);
        var series = randomDoubleSeries(random, 400);
        for (int barCount : new int[] { 1, 2, 3, 5, 14, 50, 200 }) {
            var forward = new MoneyFlowIndexIndicator(series, barCount);
            var backward = new MoneyFlowIndexIndicator(series, barCount);
            var shuffled = new MoneyFlowIndexIndicator(series, barCount);
            for (int i = 399; i >= 0; i--) {
                backward.getValue(i);
            }
            List<Integer> order = IntStream.range(0, 400).boxed().collect(Collectors.toList());
            Collections.shuffle(order, random);
            order.forEach(shuffled::getValue);
            for (int i = 0; i < 400; i++) {
                double value = forward.getValue(i).doubleValue();
                assertEquals(value, backward.getValue(i).doubleValue());
                assertEquals(value, shuffled.getValue(i).doubleValue());
                assertEquals(value, new MoneyFlowIndexIndicator(series, barCount).getValue(i).doubleValue());
                if (i < barCount) {
                    assertTrue(Double.isNaN(value));
                } else {
                    assertEquals(exactValue(series, barCount, i), value, 1e-10);
                }
            }
        }
    }

    @Test
    public void givenDoubleVolumesInOtherUnit_whenGetValue_thenReturnSameValue() {
        var series = randomDoubleSeries(new Random(7), 100);
        var scaled = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        for (int i = 0; i < 100; i++) {
            addBar(scaled, series.getBar(i).getClosePrice().doubleValue(),
                    series.getBar(i).getVolume().doubleValue() * 0x1p-40);
        }
        var mfi = new MoneyFlowIndexIndicator(series, 14);
        var scaledMfi = new MoneyFlowIndexIndicator(scaled, 14);
        for (int i = 14; i < 100; i++) {
            assertEquals(mfi.getValue(i).doubleValue(), scaledMfi.getValue(i).doubleValue());
        }
    }

    @Test
    public void givenDoubleSeries_whenLastOrHistoricalBarChanges_thenUpdateValues() {
        var random = new Random(3);
        var series = randomDoubleSeries(random, 60);
        var mfi = new MoneyFlowIndexIndicator(series, 5);
        for (int step = 0; step < 300; step++) {
            int end = series.getEndIndex();
            switch (step % 3) {
            case 0 -> addBar(series, 1 + random.nextInt(5), randomVolume(random));
            case 1 -> addTrade(series, end, random);
            default -> addTrade(series, end - random.nextInt(12), random);
            }
            assertSameAsFresh(series, mfi, 5, 14);
        }
    }

    @Test
    public void givenBoundedDoubleSeries_whenBarsAreRemoved_thenReturnSameValuesAsFreshIndicator() {
        for (int maximumBarCount : new int[] { 6, 7, 8, 20 }) {
            var random = new Random(maximumBarCount);
            var series = randomDoubleSeries(random, 5);
            series.setMaximumBarCount(maximumBarCount);
            var mfi = new MoneyFlowIndexIndicator(series, 5);
            for (int step = 0; step < 100; step++) {
                addBar(series, 1 + random.nextInt(5), randomVolume(random));
                if (step % 7 != 0) {
                    assertSameAsFresh(series, mfi, 5, 3);
                }
            }
        }
    }

    @Test
    public void givenInvalidDoubleVolume_whenItLeavesWindow_thenRecover() {
        for (double invalid : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE }) {
            double[] prices = { 1, 2, 3, 2, 3, 4, 3, 4, 5, 4 };
            double[] volumes = { 0, 10, 20, 5, invalid, 7, 9, 11, 3, 8 };
            var series = doubleSeries(prices, volumes);
            var mfi = new MoneyFlowIndexIndicator(series, 3);
            for (int i = 3; i < prices.length; i++) {
                double value = mfi.getValue(i).doubleValue();
                if (i >= 4 && i < 7) {
                    assertTrue(Double.isNaN(value));
                } else {
                    assertEquals(exactValue(series, 3, i), value, 1e-10);
                }
            }
        }
    }

    @Test
    public void givenDoubleFlowsBeyondRange_whenOnlyOneDirectionOverflows_thenReturnShareOrNaN() {
        // the sum of the falling flows is beyond the range
        double[] prices = { 4, 3, 2, 1, 2, 1 };
        double[] volumes = { 0, 5e307, 5e307, 5e307, 1e307, 1e307 };
        var series = doubleSeries(prices, volumes);
        var mfi = new MoneyFlowIndexIndicator(series, 4);
        assertEquals(exactValue(series, 4, 4), mfi.getValue(4).doubleValue(), 1e-10);
        assertEquals(exactValue(series, 4, 5), mfi.getValue(5).doubleValue(), 1e-10);
        // one flow alone is beyond the range
        for (double[] single : new double[][] { { 1, 5, 3 }, { 6, 3, 5 } }) {
            series = doubleSeries(single, new double[] { 0, 2e307, 1e308 });
            assertTrue(Double.isNaN(new MoneyFlowIndexIndicator(series, 2).getValue(2).doubleValue()));
        }
    }

    @Test
    public void givenSeriesEndingAtLargestIndex_whenGetValue_thenMatchZeroBasedSeries() {
        double[] prices = { 2, 3, 1, 5, 4, 3, 4, 2 };
        var series = series(numFactory, prices, new double[] { 0, 1, 2, 3, 4, 5, 6, 7 });
        var late = new BaseBarSeriesBuilder().withNumFactory(numFactory)
                .withBars(series.getBarData())
                .withBeginIndex(Integer.MAX_VALUE - 7)
                .build();
        for (int barCount : new int[] { 1, 3, 7 }) {
            assertEquals(new MoneyFlowIndexIndicator(series, barCount).getValue(7).doubleValue(),
                    new MoneyFlowIndexIndicator(late, barCount).getValue(Integer.MAX_VALUE).doubleValue());
        }
    }

    @Test
    public void givenBarThatDoesNotReportChanges_whenItChangesOrFails_thenDoNotKeepOldFlows() {
        Num[] volume = { DoubleNumFactory.getInstance().numOf(10) };
        var series = randomDoubleSeries(new Random(5), 9);
        Bar source = series.getLastBar();
        Bar bar = (Bar) Proxy.newProxyInstance(Bar.class.getClassLoader(), new Class<?>[] { Bar.class },
                (proxy, method, args) -> {
                    if (!method.getName().equals("getVolume")) {
                        return method.invoke(source, args);
                    }
                    if (volume[0] == null) {
                        throw new IllegalStateException();
                    }
                    return volume[0];
                });
        series.addBar(bar, true);
        var mfi = new MoneyFlowIndexIndicator(series, 3);
        var other = new MoneyFlowIndexIndicator(series, 3);
        mfi.getValue(8);
        other.getValue(8);
        assertThrows(IndexOutOfBoundsException.class, () -> mfi.getValue(9));
        volume[0] = DoubleNumFactory.getInstance().numOf(5000);
        addBar(series, 3, 1);
        addBar(series, 2, 1);
        assertEquals(new MoneyFlowIndexIndicator(series, 3).getValue(9).doubleValue(), other.getValue(9).doubleValue());
        assertEquals(new MoneyFlowIndexIndicator(series, 3).getValue(9).doubleValue(), mfi.getValue(9).doubleValue());

        var failing = new MoneyFlowIndexIndicator(series, 3);
        double expected = new MoneyFlowIndexIndicator(series, 3).getValue(5).doubleValue();
        failing.getValue(4);
        volume[0] = null;
        assertThrows(IllegalStateException.class, () -> failing.getValue(9));
        assertEquals(expected, failing.getValue(5).doubleValue());
    }

    private static void assertSameAsFresh(BarSeries series, MoneyFlowIndexIndicator mfi, int barCount, int bars) {
        int end = series.getEndIndex();
        for (int i = Math.max(series.getBeginIndex(), end - bars); i <= end; i++) {
            double fresh = new MoneyFlowIndexIndicator(series, barCount).getValue(i).doubleValue();
            assertEquals(fresh, mfi.getValue(i).doubleValue());
            if (i - barCount >= series.getBeginIndex()) {
                assertEquals(exactValue(series, barCount, i), fresh, 1e-10);
            }
        }
    }

    private static void assertLastDoubleValue(double expected, double[] prices, double[] volumes) {
        assertLastValue(expected, doubleSeries(prices, volumes));
    }

    private static void assertLastValue(double expected, BarSeries series) {
        int index = series.getEndIndex();
        var mfi = new MoneyFlowIndexIndicator(series, 3);
        for (int i = 0; i < index; i++) {
            mfi.getValue(i);
        }
        assertEquals(expected, mfi.getValue(index).doubleValue(), 1e-12);
        // the same bar after another one was added
        addBar(series, 3, 1);
        assertEquals(expected, mfi.getValue(index).doubleValue(), 1e-12);
    }

    /** Sums the window without rounding. All prices of a bar must be the same. */
    private static double exactValue(BarSeries series, int barCount, int index) {
        BigDecimal positive = BigDecimal.ZERO;
        BigDecimal negative = BigDecimal.ZERO;
        for (int i = index - barCount + 1; i <= index; i++) {
            double current = new TypicalPriceIndicator(series).getValue(i).doubleValue();
            double previous = new TypicalPriceIndicator(series).getValue(i - 1).doubleValue();
            BigDecimal flow = new BigDecimal(current)
                    .multiply(new BigDecimal(series.getBar(i).getVolume().doubleValue()));
            if (current > previous) {
                positive = positive.add(flow);
            } else if (current < previous) {
                negative = negative.add(flow);
            }
        }
        BigDecimal total = positive.add(negative);
        return total.signum() == 0 ? 50
                : positive.multiply(BigDecimal.valueOf(100)).divide(total, MathContext.DECIMAL64).doubleValue();
    }

    private static BarSeries randomDoubleSeries(Random random, int size) {
        var series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        for (int i = 0; i < size; i++) {
            addBar(series, 1 + random.nextInt(5), randomVolume(random));
        }
        return series;
    }

    /** From 1e-10 to 1e10, and sometimes 0. */
    private static double randomVolume(Random random) {
        return random.nextInt(10) == 0 ? 0 : Math.pow(10, random.nextDouble() * 20 - 10);
    }

    private static BarSeries doubleSeries(double[] prices, double[] volumes) {
        return series(DoubleNumFactory.getInstance(), prices, volumes);
    }

    private static BarSeries series(NumFactory numFactory, double[] prices, double[] volumes) {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < prices.length; i++) {
            addBar(series, prices[i], volumes[i]);
        }
        return series;
    }

    private static void addBar(BarSeries series, double price, double volume) {
        series.barBuilder().openPrice(price).closePrice(price).highPrice(price).lowPrice(price).volume(volume).add();
    }

    private static void addTrade(BarSeries series, int index, Random random) {
        // one price per bar, so that the exact sum stays simple
        series.getBar(index)
                .addTrade(series.numFactory().numOf(randomVolume(random)), series.getBar(index).getClosePrice());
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
