/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class AccumulationDistributionIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public AccumulationDistributionIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void oneBarWindowKeepsAccumulatedMoneyFlow() {
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        bounded.setMaximumBarCount(1);
        BarSeries unbounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        AccumulationDistributionIndicator actual = new AccumulationDistributionIndicator(bounded);
        AccumulationDistributionIndicator expected = new AccumulationDistributionIndicator(unbounded);
        for (int index = 0; index < 4; index++) {
            bounded.barBuilder().closePrice(3).highPrice(4).lowPrice(0).volume(10).add();
            unbounded.barBuilder().closePrice(3).highPrice(4).lowPrice(0).volume(10).add();
            assertNumEquals(5 * index, expected.getValue(index));
            assertNumEquals(expected.getValue(index), actual.getValue(index));
            if (index > 0) {
                assertNumEquals(5 * index, actual.getValue(index - 1));
                assertNumEquals(5 * index, actual.getValue(0));
                assertNumEquals(5 * index, actual.getValue(index));
            }
        }
    }

    @Test
    public void accumulationDistribution() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().closePrice(10d).highPrice(12d).lowPrice(8d).volume(200d).add(); // 2-2 * 200 / 4
        series.barBuilder().closePrice(8d).highPrice(10d).lowPrice(7d).volume(100d).add(); // 1-2 *100 / 3
        series.barBuilder().closePrice(9d).highPrice(15d).lowPrice(6d).volume(300d).add(); // 3-6 *300 /9
        series.barBuilder().closePrice(20d).highPrice(40d).lowPrice(5d).volume(50d).add(); // 15-20 *50 / 35
        series.barBuilder().closePrice(30d).highPrice(30d).lowPrice(3d).volume(600d).add(); // 27-0 *600 /27

        var ac = new AccumulationDistributionIndicator(series);
        assertNumEquals(0, ac.getValue(0));
        assertNumEquals(-100d / 3, ac.getValue(1));
        assertNumEquals(-100d - (100d / 3), ac.getValue(2));
        assertNumEquals((-250d / 35) + (-100d - (100d / 3)), ac.getValue(3));
        assertNumEquals(600d + ((-250d / 35) + (-100d - (100d / 3))), ac.getValue(4));
    }

    @Test
    public void barWithoutRangeAddsNoMoneyFlow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().closePrice(10d).highPrice(12d).lowPrice(8d).volume(200d).add();
        series.barBuilder().closePrice(8d).highPrice(10d).lowPrice(7d).volume(100d).add(); // -100 / 3
        series.barBuilder().openPrice(9d).closePrice(9d).highPrice(9d).lowPrice(9d).volume(500d).add(); // no range
        series.barBuilder().closePrice(30d).highPrice(30d).lowPrice(3d).volume(600d).add(); // +600

        AccumulationDistributionIndicator ad = new AccumulationDistributionIndicator(series);

        assertNumEquals(-100d / 3, ad.getValue(2));
        assertNumEquals(600d - 100d / 3, ad.getValue(3));
    }

    @Test
    public void unrepresentableMoneyFlowWithUnlimitedPrecisionReturnsNaNInsteadOfThrowing() {
        BarSeries series = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .build();
        series.barBuilder().openPrice(2d).closePrice(4d).highPrice(5d).lowPrice(1d).volume(100d).add();
        series.barBuilder().openPrice(2d).closePrice(3d).highPrice(4d).lowPrice(1d).volume(100d).add(); // CLV 1/3

        AccumulationDistributionIndicator ad = new AccumulationDistributionIndicator(series);

        assertNumEquals(NaN.NaN, ad.getValue(1));
    }

    @Test
    public void moneyFlowThatNeedsRoundingReturnsNaNInsteadOfThrowing() {
        NumFactory strict = DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.UNNECESSARY));
        // amount(0): otherwise the bar builder derives close * volume, which also
        // needs rounding at precision 1
        BarSeries product = new MockBarSeriesBuilder().withNumFactory(strict).build();
        product.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(2).amount(0).add();
        product.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(3).amount(0).add(); // 0.5 * 3

        assertSame(NaN.NaN, new AccumulationDistributionIndicator(product).getValue(1));

        BarSeries sum = new MockBarSeriesBuilder().withNumFactory(strict).build();
        sum.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(2).amount(0).add();
        sum.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(9).amount(0).add(); // 0 + 9
        sum.barBuilder().openPrice(2).lowPrice(1).highPrice(3).closePrice(3).volume(2).amount(0).add(); // 9 + 2

        AccumulationDistributionIndicator ad = new AccumulationDistributionIndicator(sum);
        assertThat(ad.getValue(1).bigDecimalValue()).isEqualByComparingTo("9");
        assertSame(NaN.NaN, ad.getValue(2));

        BarSeries control = new MockBarSeriesBuilder().withNumFactory(strict).build();
        control.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(2).amount(0).add();
        control.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(2).amount(0).add(); // 0.5 * 2

        assertThat(new AccumulationDistributionIndicator(control).getValue(1).bigDecimalValue())
                .isEqualByComparingTo("1");
    }
}
