/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.ta4j.core.num.NaN.NaN;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.supportresistance.BounceCountSupportIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class BounceCountSupportIndicatorTest extends AbstractIndicatorTest<BounceCountSupportIndicator, Num> {

    /**
     * Creates a new BounceCountSupportIndicatorTest instance.
     */
    public BounceCountSupportIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * Verifies that prefer lower support when bounce counts tie.
     */
    @Test
    public void shouldPreferLowerSupportWhenBounceCountsTie() {
        BarSeries series = buildSeries(7.0, 6.0, 7.0, 5.0, 7.0);
        var indicator = new BounceCountSupportIndicator(series, numOf(0));

        assertThat(indicator.getValue(4)).as("ties should favour lower support bucket").isEqualByComparingTo(numOf(5));
        assertThat(indicator.getBounceIndex(4)).isEqualTo(3);
    }

    /**
     * Verifies that group bounces within bucket size.
     */
    @Test
    public void shouldGroupBouncesWithinBucketSize() {
        BarSeries series = buildSeries(10.0, 10.6, 10.9, 10.4, 10.8, 10.2, 10.6);
        var indicator = new BounceCountSupportIndicator(series, numOf(0.5));

        assertThat(indicator.getValue(6).doubleValue()).as("support average within bucket")
                .isCloseTo(10.3, within(1e-6));
        assertThat(indicator.getBounceIndex(6)).isEqualTo(5);
    }

    /**
     * Verifies that prevent bucket drift from absorbing distant bounces.
     */
    @Test
    public void shouldPreventBucketDriftFromAbsorbingDistantBounces() {
        BarSeries series = buildSeries(12.0, 10.0, 12.0, 11.0, 12.0, 11.5, 12.0, 11.8, 12.0);
        var indicator = new BounceCountSupportIndicator(series, numOf(1.0));

        assertThat(indicator.getValue(8)).isEqualByComparingTo(numOf(10.5));
        assertThat(indicator.getBounceIndex(8)).isEqualTo(3);
    }

    /**
     * Verifies that count bounce when window starts after trend.
     */
    @Test
    public void shouldCountBounceWhenWindowStartsAfterTrend() {
        BarSeries series = buildSeries(7.0, 6.0, 5.0, 6.0);
        var indicator = new BounceCountSupportIndicator(new ClosePriceIndicator(series), 2, numOf(0));

        assertThat(indicator.getValue(3)).as("bounce within truncated window").isEqualByComparingTo(numOf(5));
        assertThat(indicator.getBounceIndex(3)).isEqualTo(2);
    }

    /**
     * Verifies that ignore bounces outside window.
     */
    @Test
    public void shouldIgnoreBouncesOutsideWindow() {
        BarSeries series = buildSeries(7.0, 6.0, 7.0, 8.0);
        var indicator = new BounceCountSupportIndicator(new ClosePriceIndicator(series), 2, numOf(0.1));

        assertThat(indicator.getValue(3)).isEqualByComparingTo(NaN);
        assertThat(indicator.getBounceIndex(3)).isEqualTo(-1);
    }

    /**
     * Verifies that return na nwhen no bounce exists.
     */
    @Test
    public void shouldReturnNaNWhenNoBounceExists() {
        BarSeries series = buildSeries(1.0, 2.0, 3.0, 4.0);
        var indicator = new BounceCountSupportIndicator(series, numOf(0.1));

        assertThat(indicator.getValue(3)).isEqualByComparingTo(NaN);
        assertThat(indicator.getBounceIndex(3)).isEqualTo(-1);
    }

    /**
     * Verifies that round trip serialize and deserialize.
     */
    @Test
    public void shouldRoundTripSerializeAndDeserialize() {
        BarSeries series = buildSeries(7.0, 6.0, 7.0, 5.0, 7.0);
        var indicator = new BounceCountSupportIndicator(series, numOf(0.1));

        String json = indicator.toJson();
        Indicator<?> restored = Indicator.fromJson(series, json);

        assertThat(restored).isInstanceOf(BounceCountSupportIndicator.class);
        var restoredIndicator = (BounceCountSupportIndicator) restored;
        assertThat(restoredIndicator.toDescriptor()).isEqualTo(indicator.toDescriptor());
        int index = series.getEndIndex();
        assertThat(restoredIndicator.getValue(index)).isEqualByComparingTo(indicator.getValue(index));
        assertThat(restoredIndicator.getBounceIndex(index)).isEqualTo(indicator.getBounceIndex(index));
        assertThat(restoredIndicator.getCountOfUnstableBars()).isEqualTo(indicator.getCountOfUnstableBars());
    }

    /**
     * Verifies that unstable bars include input warmup and lookback.
     */
    @Test
    public void unstableBarsIncludeInputWarmupAndLookback() {
        BarSeries series = buildSeries(3.0, 2.0, 3.0, 2.0, 3.0, 2.0, 3.0);
        MockIndicator price = new MockIndicator(series, 2, numOf(3), numOf(2), numOf(3), numOf(2), numOf(3), numOf(2),
                numOf(3));
        BounceCountSupportIndicator indicator = new BounceCountSupportIndicator(price, 3, numOf(0.1));

        assertThat(indicator.getCountOfUnstableBars()).isEqualTo(4);
        assertThat(indicator.getValue(3).isNaN()).isTrue();
        assertThat(indicator.getValue(4).isNaN()).isFalse();
    }

    /**
     * The full-history mode continues one running tally (owned by
     * {@code BounceCountResistanceIndicatorTest}); the support side records the
     * opposite turns and must equal a fresh count from the first bar as well.
     */
    @Test
    public void fullHistoryValuesEqualACountFromTheFirstBar() {
        Random random = new Random(11);
        double[] closes = new double[200];
        double close = 100;
        for (int i = 0; i < closes.length; i++) {
            close += Math.round((random.nextDouble() * 2 - 1) * 10) / 10.0;
            closes[i] = close;
        }
        BarSeries series = buildSeries(closes);
        var indicator = new BounceCountSupportIndicator(series, numOf(0.5));

        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            var fresh = new BounceCountSupportIndicator(series, numOf(0.5));
            Num expected = fresh.getValue(i);
            if (expected.isNaN()) {
                assertThat(indicator.getValue(i).isNaN()).as("bar %d", i).isTrue();
            } else {
                assertThat(indicator.getValue(i)).as("bar %d", i).isEqualByComparingTo(expected);
            }
            assertThat(indicator.getBounceIndex(i)).as("bounce index at bar %d", i).isEqualTo(fresh.getBounceIndex(i));
        }
    }

    /**
     * Builds series.
     */
    private BarSeries buildSeries(double... closes) {
        MockBarSeriesBuilder builder = new MockBarSeriesBuilder().withNumFactory(numFactory);
        BarSeries series = builder.build();
        for (double close : closes) {
            series.barBuilder().closePrice(close).openPrice(close).highPrice(close).lowPrice(close).volume(1).add();
        }
        return series;
    }
}
