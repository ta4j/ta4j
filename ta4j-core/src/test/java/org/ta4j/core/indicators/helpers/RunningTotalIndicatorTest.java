/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class RunningTotalIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries data;

    public RunningTotalIndicatorTest(NumFactory numFactory) {
        super((data, params) -> new RunningTotalIndicator(data, (int) params[0]), numFactory);
    }

    @BeforeEach
    public void setUp() {
        data = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
    }

    @Test
    public void calculate() {
        Indicator<Num> runningTotal = getIndicator(new ClosePriceIndicator(data), 3);
        double[] expected = new double[] { 1.0, 3.0, 6.0, 9.0, 12.0 };
        for (int i = 0; i < expected.length; i++) {
            assertNumEquals(expected[i], runningTotal.getValue(i));
        }
    }

    @Test
    public void recomputesAfterMidSeriesReplace() {
        BaseBarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(new ClosePriceIndicator(series), 3);

        assertNumEquals(12, runningTotal.getValue(4));

        series.replaceBar(2, series.barBuilder().openPrice(2).highPrice(10).lowPrice(2).closePrice(10).build());
        series.addBar(series.barBuilder().openPrice(6).highPrice(6).lowPrice(6).closePrice(6).build());

        // window [3..5] = closes 4 + 5 + 6, not a stale partial sum
        assertNumEquals(15, runningTotal.getValue(5));
    }

    @Test
    public void fastPathSurvivesAppendOnlyGrowth() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(new ClosePriceIndicator(series), 3);

        assertNumEquals(9, runningTotal.getValue(3));

        series.addBar(series.barBuilder().openPrice(6).highPrice(6).lowPrice(6).closePrice(6).build());
        assertNumEquals(12, runningTotal.getValue(4));

        series.addBar(series.barBuilder().openPrice(7).highPrice(7).lowPrice(7).closePrice(7).build());
        assertNumEquals(15, runningTotal.getValue(5));
    }

    @Test
    public void fastPathExcludesEvictedBars() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(1, 2, 3)
                .withMaxBarCount(3)
                .build();
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(new ClosePriceIndicator(series), 3);

        // Prime the cached partial sums with sequential access.
        assertNumEquals(1, runningTotal.getValue(0));
        assertNumEquals(3, runningTotal.getValue(1));
        assertNumEquals(6, runningTotal.getValue(2));

        // Appending evicts bar 0 without bumping the history revision, so the
        // cached sum of 6 (which still includes the evicted close 1) must not be
        // reused as the base for the new window.
        series.addBar(series.barBuilder().openPrice(4).highPrice(4).lowPrice(4).closePrice(4).build());
        assertNumEquals(9, runningTotal.getValue(3));
    }

    @Test
    public void anchorsAtBeginIndexAfterRemoval() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(1, 2, 3, 4)
                .withMaxBarCount(3)
                .build();
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(new ClosePriceIndicator(series), 2);

        // remaining closes are [2, 3, 4] at indices 1..3
        assertNumEquals(2, runningTotal.getValue(1));
        assertNumEquals(5, runningTotal.getValue(2));
        assertNumEquals(7, runningTotal.getValue(3));
    }

    @Test
    public void rescansAtMaximumIndex() {
        assertMaximumIndexWindow(DecimalNumFactory.getInstance(new MathContext(1)), 1, 1, 1);
        assertMaximumIndexWindow(DoubleNumFactory.getInstance(), 1e16, 1, 1);
    }

    private static void assertMaximumIndexWindow(NumFactory factory, double first, double second, double third) {
        BarSeries source = new MockBarSeriesBuilder().withNumFactory(factory).withData(first, second, third).build();
        BarSeries series = new BaseBarSeriesBuilder().withNumFactory(factory)
                .withBars(source.getBarData())
                .withBeginIndex(Integer.MAX_VALUE - 2)
                .build();
        RunningTotalIndicator total = new RunningTotalIndicator(new ClosePriceIndicator(series), 2);
        assertNumEquals(2, total.getValue(Integer.MAX_VALUE));
    }

    @Test
    public void recoversWhenInvalidValueLeavesWindow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4).build();
        FixedIndicator<Num> base = new FixedIndicator<>(series, numOf(1), NaN.NaN, numOf(3), numOf(4));
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(base, 2);

        assertTrue(runningTotal.getValue(1).isNaN());
        assertTrue(runningTotal.getValue(2).isNaN());
        assertNumEquals(7, runningTotal.getValue(3));
    }

    @Test
    public void recoversSmallContributionsWhenOpposingLargeValuesCancel() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        FixedIndicator<Num> base = new FixedIndicator<>(series, numOf(1e16), numOf(1), numOf(1), numOf(-1e16),
                numOf(1e16 + 10), numOf(0));
        RunningTotalIndicator total = new RunningTotalIndicator(base, 4);

        total.getValue(3);
        assertNumEquals(12, total.getValue(4));
    }

    @Test
    public void oneBarTotalIsTheCurrentValue() {
        NumFactory doubleFactory = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubleFactory).withData(1, 2, 3, 4).build();
        FixedIndicator<Num> source = new FixedIndicator<>(series, doubleFactory.numOf(1e16), doubleFactory.numOf(1),
                doubleFactory.numOf(2), doubleFactory.numOf(3));
        RunningTotalIndicator sequential = new RunningTotalIndicator(source, 1);
        SMAIndicator average = new SMAIndicator(source, 1);

        // (1e16 + 1) - 1e16 rounds to 0, so a running sum read 1e16, 0, 1
        assertNumEquals(1e16, sequential.getValue(0));
        assertNumEquals(1, sequential.getValue(1));
        assertNumEquals(2, sequential.getValue(2));
        for (int i = 0; i <= 3; i++) {
            assertNumEquals(source.getValue(i), average.getValue(i));
        }
        assertNumEquals(1, new RunningTotalIndicator(source, 1).getValue(1));
    }

    @Test
    public void lowPrecisionWindowDoesNotDependOnEarlierReads() {
        NumFactory fourDigits = DecimalNumFactory.getInstance(new MathContext(4, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(fourDigits).withData(1, 2, 3, 4).build();
        FixedIndicator<Num> source = new FixedIndicator<>(series, fourDigits.numOf(10000), fourDigits.numOf(1),
                fourDigits.numOf(1), fourDigits.numOf(1));
        RunningTotalIndicator sequential = new RunningTotalIndicator(source, 2);
        SMAIndicator average = new SMAIndicator(source, 2);

        // 10000 + 1 rounds to 10000 at four digits, so subtracting the outgoing
        // 10000 again gave 0 for the window [1, 1]
        assertNumEquals(10000, sequential.getValue(0));
        assertNumEquals(10000, sequential.getValue(1));
        assertNumEquals(2, sequential.getValue(2));
        assertNumEquals(2, sequential.getValue(3));
        assertNumEquals(10000, average.getValue(0));
        assertNumEquals(5000, average.getValue(1));
        assertNumEquals(1, average.getValue(2));
        assertNumEquals(2, new RunningTotalIndicator(source, 2).getValue(2));
    }

    @Test
    public void lowPrecisionTotalsFollowAppendReplaceAndEviction() {
        NumFactory fourDigits = DecimalNumFactory.getInstance(new MathContext(4, RoundingMode.HALF_UP));
        BaseBarSeries series = new MockBarSeriesBuilder().withNumFactory(fourDigits)
                .withData(1, 10000, 1)
                .withMaxBarCount(4)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        RunningTotalIndicator sequential = new RunningTotalIndicator(close, 2);

        // 10000 + 1 at four digits; the running sum gave 1 + 10000 - 1 = 9999
        assertNumEquals(1, sequential.getValue(0));
        assertNumEquals(10000, sequential.getValue(1));
        assertNumEquals(10000, sequential.getValue(2));
        assertSequentialMatchesColdReads(series, close, sequential);

        // window [1, 1]; the running sum gave 10000 + 1 - 10000 = 0
        series.addBar(closeBar(series, 1));
        assertNumEquals(2, sequential.getValue(3));
        assertSequentialMatchesColdReads(series, close, sequential);

        // the fifth bar evicts the first
        series.addBar(closeBar(series, 1));
        assertEquals(1, series.getBeginIndex());
        assertNumEquals(2, sequential.getValue(4));
        assertSequentialMatchesColdReads(series, close, sequential);

        series.replaceBar(3, closeBar(series, 3));
        assertNumEquals(4, sequential.getValue(3));
        assertNumEquals(4, sequential.getValue(4));
        assertSequentialMatchesColdReads(series, close, sequential);

        series.addBar(closeBar(series, 1));
        assertNumEquals(2, sequential.getValue(5));
        assertSequentialMatchesColdReads(series, close, sequential);
    }

    @Test
    public void lowPrecisionTotalRecoversWhenInvalidValueLeavesWindow() {
        NumFactory fourDigits = DecimalNumFactory.getInstance(new MathContext(4, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(fourDigits).withData(1, 2, 3, 4).build();
        FixedIndicator<Num> base = new FixedIndicator<>(series, fourDigits.numOf(1), NaN.NaN, fourDigits.numOf(3),
                fourDigits.numOf(4));
        RunningTotalIndicator runningTotal = new RunningTotalIndicator(base, 2);

        assertNumEquals(1, runningTotal.getValue(0));
        assertTrue(runningTotal.getValue(1).isNaN());
        assertTrue(runningTotal.getValue(2).isNaN());
        assertNumEquals(7, runningTotal.getValue(3));
    }

    private static Bar closeBar(BarSeries series, double close) {
        return series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).build();
    }

    private static void assertSequentialMatchesColdReads(BarSeries series, Indicator<Num> source,
            RunningTotalIndicator sequential) {
        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            assertNumEquals(new RunningTotalIndicator(source, 2).getValue(i), sequential.getValue(i));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void serializationRoundTrip() {
        Indicator<Num> base = new ClosePriceIndicator(data);
        RunningTotalIndicator indicator = new RunningTotalIndicator(base, 3);

        String json = indicator.toJson();
        Indicator<Num> restored = (Indicator<Num>) Indicator.fromJson(data, json);

        assertEquals(indicator.toDescriptor(), restored.toDescriptor());
        for (int i = data.getBeginIndex(); i <= data.getEndIndex(); i++) {
            assertNumEquals(indicator.getValue(i), restored.getValue(i));
        }
    }

    @Test
    public void transientSourceValueDoesNotCorruptThePartialSum() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(0, 0, 0, 0, 0, 1, 0, 0)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicInteger transientReads = new AtomicInteger(1);
        CachedIndicator<Num> flaky = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                if (index == 5 && transientReads.getAndDecrement() > 0) {
                    markResultTransient();
                    return NaN.NaN;
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        RunningTotalIndicator total = new RunningTotalIndicator(new HighestValueIndicator(flaky, 2), 1);
        RunningTotalIndicator clean = new RunningTotalIndicator(new HighestValueIndicator(close, 2), 1);

        total.getValue(4);
        total.getValue(5);

        assertNumEquals(clean.getValue(6), total.getValue(6));
        assertNumEquals(clean.getValue(5), total.getValue(5));
    }
}
