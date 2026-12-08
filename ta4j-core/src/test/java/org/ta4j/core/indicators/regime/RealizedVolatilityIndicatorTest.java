/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class RealizedVolatilityIndicatorTest extends AbstractIndicatorTest<RealizedVolatilityIndicator, Num> {

    public RealizedVolatilityIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void matchesRootMeanSquareOfLogReturns() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 110, 99, 108.9, 108.9)
                .build();
        RealizedVolatilityIndicator volatility = new RealizedVolatilityIndicator(series, 2);

        assertThat(volatility.getCountOfUnstableBars()).isEqualTo(2);
        assertThat(volatility.getValue(1).isNaN()).isTrue();
        double up = Math.log(1.1);
        double down = Math.log(0.9);
        assertClose(Math.sqrt((up * up + down * down) / 2), volatility.getValue(2), 1e-12);
        assertClose(Math.sqrt((down * down + up * up) / 2), volatility.getValue(3), 1e-12);
        assertClose(Math.sqrt(up * up / 2), volatility.getValue(4), 1e-12);
        assertThat(volatility.getBarCount()).isEqualTo(2);
    }

    @Test
    public void constantGrowthHasVolatilityEqualToTheGrowthRate() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < 12; i++) {
            series.barBuilder().closePrice(100 * Math.exp(-0.02 * i)).add();
        }
        RealizedVolatilityIndicator volatility = new RealizedVolatilityIndicator(series, 5);

        assertClose(0.02, volatility.getValue(11), 1e-9);
    }

    @Test
    public void undefinedPriceOnlyAffectsWindowsThatContainIt() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 110, 0, 110, 121, 133.1, 146.41)
                .build();
        RealizedVolatilityIndicator volatility = new RealizedVolatilityIndicator(series, 2);

        assertThat(volatility.getValue(2).isNaN()).isTrue();
        assertThat(volatility.getValue(3).isNaN()).isTrue();
        assertThat(volatility.getValue(4).isNaN()).isTrue();
        assertClose(Math.log(1.1), volatility.getValue(5), 1e-9);
        assertClose(Math.log(1.1), volatility.getValue(6), 1e-9);
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        assertThrows(IllegalArgumentException.class, () -> new RealizedVolatilityIndicator(series, 0));
        assertThrows(NullPointerException.class, () -> new RealizedVolatilityIndicator((Indicator<Num>) null, 2));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport.serializationSeries(numFactory);
        RealizedVolatilityIndicator volatility = new RealizedVolatilityIndicator(new ClosePriceIndicator(series), 5);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series, volatility,
                IndicatorSerializationRoundTripTestSupport.stableIndexes(series));
    }

    private static void assertClose(double expected, Num actual, double tolerance) {
        assertThat(actual.doubleValue()).isCloseTo(expected, within(tolerance));
    }
}
