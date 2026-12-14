/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.indicators.regime.RegimeTestSeries.assertClose;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;

public class VolatilityOfVolatilityIndicatorTest {

    @Test
    public void stableVolatilityHasNoVolatilityOfVolatility() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries
                .concat(RegimeTestSeries.alternatingReturns(80, 0.01), RegimeTestSeries.alternatingReturns(10, 0.03)));
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(), logPrices);
        VolatilityOfVolatilityIndicator volOfVol = new VolatilityOfVolatilityIndicator(series);

        assertThat(volOfVol.getCountOfUnstableBars()).isEqualTo(69);
        assertThat(volOfVol.getValue(68).isNaN()).isTrue();
        assertClose(0, volOfVol.getValue(69), 1e-9);
        assertClose(0, volOfVol.getValue(80), 1e-9);
        Num transition = volOfVol.getValue(85);
        assertThat(Num.isFinite(transition)).isTrue();
        assertThat(transition.doubleValue()).isGreaterThan(0.001);
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries.gaussianReturns(13L, 120, 0.01));
        RegimeTestSeries.assertNoLookAhead(logPrices, 80,
                series -> new VolatilityOfVolatilityIndicator(new ClosePriceIndicator(series), 5, 20));
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(), new double[] { 0, 0 });
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        assertThrows(IllegalArgumentException.class, () -> new VolatilityOfVolatilityIndicator(close, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new VolatilityOfVolatilityIndicator(close, 5, 1));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport
                .serializationSeries(DoubleNumFactory.getInstance());
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new VolatilityOfVolatilityIndicator(new ClosePriceIndicator(series), 10, 60), 150, 159);
    }
}
