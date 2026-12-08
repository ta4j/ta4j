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

public class TrendDecelerationIndicatorTest {

    private static final int BAR_COUNT = 5;

    private static double[] quadraticLogPrices(double linear, double quadratic) {
        double[] logPrices = new double[41];
        for (int i = 0; i < logPrices.length; i++) {
            logPrices[i] = Math.log(100) + linear * i + quadratic * i * i;
        }
        return logPrices;
    }

    private static TrendDecelerationIndicator deceleration(double linear, double quadratic) {
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(),
                quadraticLogPrices(linear, quadratic));
        return new TrendDecelerationIndicator(new ClosePriceIndicator(series), BAR_COUNT);
    }

    @Test
    public void flatteningTrendsArePositiveAndSteepeningTrendsNegative() {
        // The rolling OLS slope of a quadratic moves by 2 * quadratic per bar.
        TrendDecelerationIndicator flatteningUptrend = deceleration(0.02, -0.0002);
        TrendDecelerationIndicator steepeningUptrend = deceleration(0.02, 0.0002);
        TrendDecelerationIndicator flatteningDowntrend = deceleration(-0.02, 0.0002);
        TrendDecelerationIndicator straightTrend = deceleration(0.02, 0);

        assertThat(flatteningUptrend.getCountOfUnstableBars()).isEqualTo(2 * (BAR_COUNT - 1));
        assertThat(flatteningUptrend.getValue(7).isNaN()).isTrue();
        assertClose(0.0004, flatteningUptrend.getValue(8), 1e-9);
        assertClose(0.0004, flatteningUptrend.getValue(40), 1e-9);
        assertClose(-0.0004, steepeningUptrend.getValue(40), 1e-9);
        assertClose(0.0004, flatteningDowntrend.getValue(40), 1e-9);
        assertClose(0, straightTrend.getValue(40), 1e-9);
        assertClose(0.02 - 0.0004 * 38, flatteningUptrend.slope(40), 1e-9);
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries.gaussianReturns(19L, 120, 0.01));
        RegimeTestSeries.assertNoLookAhead(logPrices, 70,
                series -> new TrendDecelerationIndicator(new ClosePriceIndicator(series), 10));
    }

    @Test
    public void undefinedPriceIsNaNWhileInAWindowThenRecovers() {
        double[] closes = new double[30];
        for (int i = 0; i < closes.length; i++) {
            closes[i] = 100 * Math.exp(0.01 * i);
        }
        closes[12] = Double.NaN;
        BarSeries series = RegimeTestSeries.fromCloses(DoubleNumFactory.getInstance(), closes);
        TrendDecelerationIndicator deceleration = new TrendDecelerationIndicator(new ClosePriceIndicator(series),
                BAR_COUNT);

        assertClose(0, deceleration.getValue(11), 1e-9);
        for (int i = 12; i <= 20; i++) {
            assertThat(deceleration.getValue(i).isNaN()).as("NaN at %s", i).isTrue();
        }
        assertClose(0, deceleration.getValue(21), 1e-9);
        assertClose(0.01, deceleration.slope(21), 1e-9);
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = RegimeTestSeries.fromLogPrices(DoubleNumFactory.getInstance(), new double[] { 0, 0 });
        assertThrows(IllegalArgumentException.class,
                () -> new TrendDecelerationIndicator(new ClosePriceIndicator(series), 1));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport
                .serializationSeries(DoubleNumFactory.getInstance());
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new TrendDecelerationIndicator(new ClosePriceIndicator(series), 20), 150, 159);
    }
}
