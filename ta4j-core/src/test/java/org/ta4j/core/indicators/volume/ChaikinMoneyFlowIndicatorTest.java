/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.NumFactory;

public class ChaikinMoneyFlowIndicatorTest {

    @Test
    public void recoversAfterVolumeDenominatorOverflows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        for (double volume : new double[] { 1e308, 1e308, 1, 1 }) {
            series.barBuilder().lowPrice(0).highPrice(4).closePrice(3).volume(volume).amount(0).add();
        }
        ChaikinMoneyFlowIndicator cmf = new ChaikinMoneyFlowIndicator(series, 2);
        assertSame(NaN.NaN, cmf.getValue(1));
        assertNumEquals(0.5, cmf.getValue(2));
        assertNumEquals(0.5, cmf.getValue(3));
    }

    @Test
    public void getValue() {

        BarSeries series = new MockBarSeriesBuilder().build();
        series.barBuilder().highPrice(62.34).lowPrice(61.37).closePrice(62.15).volume(7849.025).add();
        series.barBuilder().highPrice(62.05).lowPrice(60.69).closePrice(60.81).volume(11692.075).add();
        series.barBuilder().highPrice(62.27).lowPrice(60.10).closePrice(60.45).volume(10575.307).add();
        series.barBuilder().highPrice(60.79).lowPrice(58.61).closePrice(59.18).volume(13059.128).add();
        series.barBuilder().highPrice(59.93).lowPrice(58.71).closePrice(59.24).volume(20733.508).add();
        series.barBuilder().highPrice(61.75).lowPrice(59.86).closePrice(60.20).volume(29630.096).add();
        series.barBuilder().highPrice(60.00).lowPrice(57.97).closePrice(58.48).volume(17705.294).add();
        series.barBuilder().highPrice(59.00).lowPrice(58.02).closePrice(58.24).volume(7259.203).add();
        series.barBuilder().highPrice(59.07).lowPrice(57.48).closePrice(58.69).volume(10474.629).add();
        series.barBuilder().highPrice(59.22).lowPrice(58.30).closePrice(58.65).volume(5203.714).add();
        series.barBuilder().highPrice(58.75).lowPrice(57.83).closePrice(58.47).volume(3422.865).add();
        series.barBuilder().highPrice(58.65).lowPrice(57.86).closePrice(58.02).volume(3962.150).add();
        series.barBuilder().highPrice(58.47).lowPrice(57.91).closePrice(58.17).volume(4095.905).add();
        series.barBuilder().highPrice(58.25).lowPrice(57.83).closePrice(58.07).volume(3766.006).add();
        series.barBuilder().highPrice(58.35).lowPrice(57.53).closePrice(58.13).volume(4239.335).add();
        series.barBuilder().highPrice(59.86).lowPrice(58.58).closePrice(58.94).volume(8039.979).add();
        series.barBuilder().openPrice(58.30).highPrice(59.53).lowPrice(58.30).closePrice(59.10).volume(6956.717).add();
        series.barBuilder().highPrice(62.10).lowPrice(58.53).closePrice(61.92).volume(18171.552).add();
        series.barBuilder().highPrice(62.16).lowPrice(59.80).closePrice(61.37).volume(22225.894).add();

        series.barBuilder().highPrice(62.67).lowPrice(60.93).closePrice(61.68).volume(14613.509).add();
        series.barBuilder().highPrice(62.38).lowPrice(60.15).closePrice(62.09).volume(12319.763).add();
        series.barBuilder().highPrice(63.73).lowPrice(62.26).closePrice(62.89).volume(15007.690).add();
        series.barBuilder().highPrice(63.85).lowPrice(63.00).closePrice(63.53).volume(8879.667).add();
        series.barBuilder().highPrice(66.15).lowPrice(63.58).closePrice(64.01).volume(22693.812).add();
        series.barBuilder().openPrice(64.07).highPrice(65.34).lowPrice(64.07).closePrice(64.77).volume(10191.814).add();
        series.barBuilder().highPrice(66.48).lowPrice(65.20).closePrice(65.22).volume(10074.152).add();
        series.barBuilder().highPrice(65.23).lowPrice(63.21).closePrice(63.28).volume(9411.620).add();
        series.barBuilder().highPrice(63.40).lowPrice(61.88).closePrice(62.40).volume(10391.690).add();
        series.barBuilder().highPrice(63.18).lowPrice(61.11).closePrice(61.55).volume(8926.512).add();
        series.barBuilder().highPrice(62.70).lowPrice(61.25).closePrice(62.69).volume(7459.575).add();

        var cmf = new ChaikinMoneyFlowIndicator(series, 20);

        assertNumEquals(0.6082, cmf.getValue(0));
        assertNumEquals(-0.2484, cmf.getValue(1));
        assertNumEquals(-0.1211, cmf.getValue(19));
        assertNumEquals(-0.0997, cmf.getValue(20));
        assertNumEquals(-0.0659, cmf.getValue(21));
        assertNumEquals(-0.0257, cmf.getValue(22));
        assertNumEquals(-0.0617, cmf.getValue(23));
        assertNumEquals(-0.0481, cmf.getValue(24));
        assertNumEquals(-0.0086, cmf.getValue(25));
        assertNumEquals(-0.0087, cmf.getValue(26));
        assertNumEquals(-0.005, cmf.getValue(27));
        assertNumEquals(-0.0574, cmf.getValue(28));
        assertNumEquals(-0.0148, cmf.getValue(29));
    }

    @Test
    public void unrepresentableQuotientWithUnlimitedPrecisionReturnsNaNInsteadOfThrowing() {
        BarSeries series = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .build();
        series.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(100).add(); // CLV 0.5
        series.barBuilder().openPrice(2).lowPrice(1).highPrice(4).closePrice(4).volume(200).add(); // CLV 1
        series.barBuilder().openPrice(2).lowPrice(1).highPrice(4).closePrice(4).volume(300).add(); // CLV 1

        var cmf = new ChaikinMoneyFlowIndicator(series, 2);

        assertThat(cmf.getValue(0).bigDecimalValue()).isEqualByComparingTo("0.5"); // 50 / 100
        assertSame(NaN.NaN, cmf.getValue(1)); // 250 / 300
        assertThat(cmf.getValue(2).bigDecimalValue()).isEqualByComparingTo("1"); // 500 / 500
    }

    @Test
    public void overflowingVolumeSumReturnsNaNInsteadOfZero() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        series.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(1e308).add(); // CLV 1
        series.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(1e308).add(); // CLV 0

        var cmf = new ChaikinMoneyFlowIndicator(series, 2);

        assertNumEquals(1, cmf.getValue(0));
        assertSame(NaN.NaN, cmf.getValue(1)); // 1e308 / (1e308 + 1e308 = Infinity) would be 0

        BarSeries normal = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        normal.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(100).add();
        normal.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(100).add();

        assertNumEquals(0.5, new ChaikinMoneyFlowIndicator(normal, 2).getValue(1));
    }

    @Test
    public void unrepresentableIntermediateWithoutRoundingReturnsNaNInsteadOfThrowing() {
        NumFactory strict = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.UNNECESSARY));
        // amount(0): otherwise the bar builder derives close * volume, which also
        // needs rounding at precision 1

        // CLV 0.5 is exact, but 0.5 * 3 = 1.5 needs rounding at precision 1
        BarSeries product = new MockBarSeriesBuilder().withNumFactory(strict).build();
        product.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(3).amount(0).add();
        assertSame(NaN.NaN, new ChaikinMoneyFlowIndicator(product, 1).getValue(0));

        BarSeries productControl = new MockBarSeriesBuilder().withNumFactory(strict).build();
        productControl.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(2).amount(0).add();
        assertThat(new ChaikinMoneyFlowIndicator(productControl, 1).getValue(0).bigDecimalValue())
                .isEqualByComparingTo("0.5");

        // CLV 0, but the volume sum 9 + 2 = 11 needs rounding at precision 1
        BarSeries volumeSum = new MockBarSeriesBuilder().withNumFactory(strict).build();
        volumeSum.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(9).amount(0).add();
        volumeSum.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(2).amount(0).add();
        var cmf = new ChaikinMoneyFlowIndicator(volumeSum, 2);
        assertThat(cmf.getValue(0).bigDecimalValue()).isEqualByComparingTo("0");
        assertSame(NaN.NaN, cmf.getValue(1));

        BarSeries volumeSumControl = new MockBarSeriesBuilder().withNumFactory(strict).build();
        volumeSumControl.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(9).amount(0).add();
        volumeSumControl.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(2).volume(1).amount(0).add();
        assertThat(new ChaikinMoneyFlowIndicator(volumeSumControl, 2).getValue(1).bigDecimalValue())
                .isEqualByComparingTo("0");
    }

    @Test
    public void windowStartingBeforeTheRetainedHeadCountsOnlyRetainedBars() {
        for (NumFactory factory : new NumFactory[] { DoubleNumFactory.getInstance(),
                DecimalNumFactory.getInstance() }) {
            BarSeries series = sixIdenticalBars(factory);
            series.setMaximumBarCount(3);
            var cmf = new ChaikinMoneyFlowIndicator(series, 3);

            assertEquals(3, series.getBeginIndex());
            for (int i = 3; i <= 5; i++) {
                // evicted indices read the first retained bar: counting them would give 3, 1.5
                assertNumEquals(1, cmf.getValue(i));
            }
        }
    }

    @Test
    public void warmedInstanceRecomputesTheRetainedWindowAfterEviction() {
        for (NumFactory factory : new NumFactory[] { DoubleNumFactory.getInstance(),
                DecimalNumFactory.getInstance() }) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).build();
            for (int i = 0; i < 6; i++) {
                // CLV 0 for the bars that will be evicted, CLV 1 for the retained ones
                series.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(i < 3 ? 2 : 3).volume(10).add();
            }
            var cmf = new ChaikinMoneyFlowIndicator(series, 3);
            assertNumEquals(1.0 / 3, cmf.getValue(3));
            assertNumEquals(2.0 / 3, cmf.getValue(4));
            assertNumEquals(1, cmf.getValue(5));

            series.setMaximumBarCount(3);

            assertEquals(3, series.getBeginIndex());
            for (int i = 3; i <= 5; i++) {
                // only retained bars count now; the warmed values 1/3 and 2/3 are stale
                assertNumEquals(1, cmf.getValue(i));
            }
        }
    }

    private static BarSeries sixIdenticalBars(NumFactory factory) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).build();
        for (int i = 0; i < 6; i++) {
            series.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(10).add(); // CLV 1
        }
        return series;
    }

    @Test
    public void barWithoutRangeAddsVolumeButNoMoneyFlow() {
        BarSeries series = new MockBarSeriesBuilder().build();
        series.barBuilder().closePrice(10d).highPrice(12d).lowPrice(8d).volume(200d).add();
        series.barBuilder().closePrice(8d).highPrice(10d).lowPrice(7d).volume(100d).add(); // -100 / 3
        series.barBuilder().openPrice(9d).closePrice(9d).highPrice(9d).lowPrice(9d).volume(500d).add(); // no range
        series.barBuilder().closePrice(30d).highPrice(30d).lowPrice(3d).volume(600d).add(); // +600

        var cmf = new ChaikinMoneyFlowIndicator(series, 2);

        assertNumEquals((-100d / 3) / 600, cmf.getValue(2));
        assertNumEquals(600d / 1100, cmf.getValue(3));
    }
}
