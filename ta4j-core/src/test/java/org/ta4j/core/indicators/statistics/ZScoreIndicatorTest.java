/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.TestUtils.assertNumEquals;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.ConstantIndicator;
import org.ta4j.core.indicators.helpers.DifferenceIndicator;
import org.ta4j.core.indicators.helpers.FixedNumIndicator;
import org.ta4j.core.indicators.helpers.LogReturnIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class ZScoreIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries series;

    /**
     * Creates a new ZScoreIndicatorTest instance.
     */
    public ZScoreIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * Initializes the test fixtures used by these scenarios.
     */
    @BeforeEach
    public void setUp() {
        series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.barBuilder().closePrice(10).openPrice(10).highPrice(10).lowPrice(10).volume(1).add();
        series.barBuilder().closePrice(12).openPrice(12).highPrice(12).lowPrice(12).volume(1).add();
    }

    /**
     * Verifies that compute zscore from constant inputs.
     */
    @Test
    public void shouldComputeZScoreFromConstantInputs() {
        var deviation = new ConstantIndicator<>(series, numFactory.numOf(5));
        var std = new ConstantIndicator<>(series, numFactory.numOf(2));
        var zScore = new ZScoreIndicator(deviation, std);

        assertNumEquals(2.5, zScore.getValue(0));
        assertNumEquals(2.5, zScore.getValue(1));
    }

    /**
     * Verifies that return na nwhen standard deviation is zero.
     */
    @Test
    public void shouldReturnNaNWhenStandardDeviationIsZero() {
        var deviation = new ConstantIndicator<>(series, numFactory.numOf(1));
        var std = new ConstantIndicator<>(series, numFactory.zero());
        var zScore = new ZScoreIndicator(deviation, std);

        assertThat(zScore.getValue(0).isNaN()).isTrue();
    }

    /**
     * Verifies that respect unstable bars from inputs.
     */
    @Test
    public void shouldRespectUnstableBarsFromInputs() {
        var closePrice = new ClosePriceIndicator(series);
        var deviation = new DifferenceIndicator(closePrice);
        var std = new ConstantIndicator<>(series, numFactory.one());
        var zScore = new ZScoreIndicator(deviation, std);

        assertThat(zScore.getCountOfUnstableBars()).isEqualTo(1);
        assertThat(zScore.getValue(0).isNaN()).isTrue();
        assertNumEquals(2.0, zScore.getValue(1));
    }

    /**
     * Verifies that round trip serialize and deserialize.
     */
    @Test
    public void shouldRoundTripSerializeAndDeserialize() {
        var deviation = new ConstantIndicator<>(series, numFactory.numOf(5));
        var std = new ConstantIndicator<>(series, numFactory.numOf(2));
        var zScore = new ZScoreIndicator(deviation, std);

        String json = zScore.toJson();
        Indicator<?> restored = Indicator.fromJson(series, json);

        assertThat(restored).isInstanceOf(ZScoreIndicator.class);
        assertThat(restored.toDescriptor()).isEqualTo(zScore.toDescriptor());
        assertThat(restored.getCountOfUnstableBars()).isEqualTo(zScore.getCountOfUnstableBars());
        @SuppressWarnings("unchecked")
        Indicator<Num> restoredIndicator = (Indicator<Num>) restored;
        assertThat(restoredIndicator.getValue(1)).isEqualByComparingTo(zScore.getValue(1));
    }

    @Test
    public void rollingZScoreUsesOnlyTheTrailingWindow() {
        BarSeries data = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 10).build();
        ZScoreIndicator zScore = ZScoreIndicator.ofRolling(new ClosePriceIndicator(data), 3);

        assertThat(zScore.getValue(1).isNaN()).isTrue();
        assertThat(zScore.getValue(2).doubleValue()).isCloseTo(1 / Math.sqrt(2.0 / 3), within(1e-9));
        double mean = 17.0 / 3;
        double deviation = Math.sqrt((Math.pow(3 - mean, 2) + Math.pow(4 - mean, 2) + Math.pow(10 - mean, 2)) / 3);
        assertThat(zScore.getValue(4).doubleValue()).isCloseTo((10 - mean) / deviation, within(1e-9));
    }

    @Test
    public void rollingZScoreStartsAfterTheSourceWarmUp() {
        BarSeries data = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 101, 103, 102, 105, 104)
                .build();
        ZScoreIndicator zScore = ZScoreIndicator.ofRolling(new LogReturnIndicator(data), 3);

        assertThat(zScore.getCountOfUnstableBars()).isEqualTo(3);
        assertThat(zScore.getValue(2).isNaN()).isTrue();
        assertThat(zScore.getValue(3).isNaN()).isFalse();
        assertThat(zScore.getValue(5).isNaN()).isFalse();
    }

    @Test
    public void rollingZScoreIsUndefinedWhenTheDeviationOverflows() {
        BarSeries data = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 1)
                .build();
        ZScoreIndicator overflowing = ZScoreIndicator.ofRolling(new FixedNumIndicator(data, -1e200, 1e200), 2);
        ZScoreIndicator ordinary = ZScoreIndicator.ofRolling(new FixedNumIndicator(data, -1, 1), 2);

        assertThat(overflowing.getValue(1).isNaN()).isTrue();
        assertThat(ordinary.getValue(1).doubleValue()).isCloseTo(1, within(1e-12));
    }

    @Test
    public void rollingZScoreRejectsInvalidWindows() {
        assertThrows(IllegalArgumentException.class,
                () -> ZScoreIndicator.ofRolling(new ClosePriceIndicator(series), 1));
    }
}
