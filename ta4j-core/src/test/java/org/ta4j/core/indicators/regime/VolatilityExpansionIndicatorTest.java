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

public class VolatilityExpansionIndicatorTest {

    @Test
    public void stepChangeInVarianceShowsAsExpansion() {
        // 70 bars of +/-1% chop, then 10 bars of +/-3% chop.
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries
                .concat(RegimeTestSeries.alternatingReturns(70, 0.01), RegimeTestSeries.alternatingReturns(10, 0.03)));
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(), logPrices);
        VolatilityExpansionIndicator expansion = new VolatilityExpansionIndicator(series);

        assertThat(expansion.getCountOfUnstableBars()).isEqualTo(60);
        assertThat(expansion.getValue(59).isNaN()).isTrue();
        assertClose(0, expansion.getValue(60), 1e-9);
        assertClose(0, expansion.getValue(70), 1e-9);
        // At bar 80 the short window holds only 3% moves; the long one holds 50 x 1%
        // and 10 x 3%.
        double longVolatility = Math.sqrt((50 * 0.0001 + 10 * 0.0009) / 60);
        assertClose(Math.log(0.03 / longVolatility), expansion.getValue(80), 1e-9);
        Num transition = expansion.getValue(75);
        assertThat(Num.isFinite(transition)).isTrue();
        assertThat(transition.doubleValue()).isPositive();
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries.gaussianReturns(11L, 120, 0.01));
        RegimeTestSeries.assertNoLookAhead(logPrices, 80,
                series -> new VolatilityExpansionIndicator(new ClosePriceIndicator(series), 5, 30));
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(), new double[] { 0, 0 });
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        assertThrows(IllegalArgumentException.class, () -> new VolatilityExpansionIndicator(close, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new VolatilityExpansionIndicator(close, 10, 10));
    }

    @Test
    public void flatPricesAreUndefined() {
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(),
                RegimeTestSeries.constant(20, 1));
        VolatilityExpansionIndicator expansion = new VolatilityExpansionIndicator(new ClosePriceIndicator(series), 2,
                5);
        assertThat(expansion.getValue(19).isNaN()).isTrue();
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport
                .serializationSeries(DoubleNumFactory.getInstance());
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new VolatilityExpansionIndicator(new ClosePriceIndicator(series), 10, 60), 150, 159);
    }
}
