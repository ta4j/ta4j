/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.indicators.regime.RegimeTestSeries.assertClose;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class EfficiencyDecayIndicatorTest extends AbstractIndicatorTest<EfficiencyDecayIndicator, Num> {

    public EfficiencyDecayIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * Clean +1 uptrend (bars 1..20), +1/-0.5 chop (21..30), then a clean -1
     * downtrend (31..45).
     */
    private static double[] trendChopReversal() {
        double[] prices = new double[46];
        prices[0] = 100;
        for (int i = 1; i < prices.length; i++) {
            double move = i <= 20 ? 1 : i <= 30 ? (i % 2 == 1 ? 1 : -0.5) : -1;
            prices[i] = prices[i - 1] + move;
        }
        return prices;
    }

    @Test
    public void cleanTrendHasNoDecayAndChopDecaysAgainstThePeak() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(trendChopReversal()).build();
        EfficiencyDecayIndicator decay = new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 5);

        assertThat(decay.getCountOfUnstableBars()).isEqualTo(5);
        assertThat(decay.getValue(4).isNaN()).isTrue();
        assertClose(0, decay.getValue(5), 1e-12);
        assertClose(0, decay.getValue(20), 1e-12);
        // Bar 25 window moves: +1 -0.5 +1 -0.5 +1 -> ER = 2 / 4.
        assertClose(0.5, decay.efficiencyRatio(25), 1e-12);
        assertClose(1, decay.peakEfficiencyRatio(25), 1e-12);
        assertClose(0.5, decay.getValue(25), 1e-12);
        // Bar 26 window moves: -0.5 +1 -0.5 +1 -0.5 -> ER = 0.5 / 3.5.
        assertClose(1 - 1.0 / 7, decay.getValue(26), 1e-12);
    }

    @Test
    public void directionFlipRestartsThePeak() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(trendChopReversal()).build();
        EfficiencyDecayIndicator decay = new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 5);

        // Bar 31 closes where bar 26 did: no direction, so the value is undefined.
        assertThat(decay.getValue(31).isNaN()).isTrue();
        // From bar 32 the 5-bar change is negative: a new trend whose peak starts
        // there.
        assertClose(0, decay.getValue(32), 1e-12);
        assertClose(0, decay.getValue(40), 1e-12);
        assertClose(1, decay.peakEfficiencyRatio(40), 1e-12);
    }

    @Test
    public void undefinedPriceIsNaNWhileInTheWindowAndThePeakRestartsAfterIt() {
        // Clean +1 uptrend to bar 19, an undefined bar 20, then +1/-0.5 chop.
        double[] closes = new double[36];
        closes[0] = 100;
        for (int i = 1; i < 20; i++) {
            closes[i] = closes[i - 1] + 1;
        }
        closes[20] = Double.NaN;
        closes[21] = 121;
        for (int i = 22; i < closes.length; i++) {
            closes[i] = closes[i - 1] + (i % 2 == 0 ? 1 : -0.5);
        }
        BarSeries series = RegimeTestSeries.fromCloses(numFactory, closes);
        EfficiencyDecayIndicator decay = new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 5);

        assertClose(0, decay.getValue(19), 1e-12);
        for (int i = 20; i <= 25; i++) {
            assertThat(decay.getValue(i).isNaN()).as("NaN at %s", i).isTrue();
        }
        // Bar 26 window moves: +1 -0.5 +1 -0.5 +1 -> ER = 0.5. The pre-gap peak of 1
        // is forgotten, so the new run starts at its own peak.
        assertClose(0.5, decay.peakEfficiencyRatio(26), 1e-12);
        assertClose(0, decay.getValue(26), 1e-12);
        // Bar 27 window moves: -0.5 +1 -0.5 +1 -0.5 -> ER = 1/7 against a 0.5 peak.
        assertClose(1 - 2.0 / 7, decay.getValue(27), 1e-12);
    }

    @Test
    public void boundedSeriesCarriesThePeakAcrossHeadAdvances() {
        double[] closes = trendChopReversal();
        BarSeries unboundedSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closes).build();
        EfficiencyDecayIndicator unbounded = new EfficiencyDecayIndicator(new ClosePriceIndicator(unboundedSeries), 5);

        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.setMaximumBarCount(6);
        EfficiencyDecayIndicator bounded = new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 5);
        for (int i = 0; i < closes.length; i++) {
            series.barBuilder().closePrice(closes[i]).add();
            Num expected = unbounded.getValue(i);
            Num actual = bounded.getValue(i);
            if (expected.isNaN()) {
                assertThat(actual.isNaN()).as("NaN at %s", i).isTrue();
            } else {
                assertClose(expected.doubleValue(), actual, 1e-12);
            }
        }
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries.gaussianReturns(17L, 120, 0.01));
        RegimeTestSeries.assertNoLookAhead(logPrices, 70,
                series -> new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 10));
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        assertThrows(IllegalArgumentException.class,
                () -> new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 0));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport.serializationSeries(numFactory);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new EfficiencyDecayIndicator(new ClosePriceIndicator(series), 20), 150, 159);
    }
}
