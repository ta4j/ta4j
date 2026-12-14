/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.indicators.regime.RegimeTestSeries.assertClose;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class MomentumDisagreementIndicatorTest extends AbstractIndicatorTest<MomentumDisagreementIndicator, Num> {

    private static final int SLOW = 40;
    private static final int FAST = 5;

    public MomentumDisagreementIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /** A clean 1% uptrend for 60 bars, then a 2% per bar pullback. */
    private static double[] trendThenPullback() {
        return RegimeTestSeries.cumulate(
                RegimeTestSeries.concat(RegimeTestSeries.constant(60, 0.01), RegimeTestSeries.constant(8, -0.02)));
    }

    @Test
    public void cleanTrendHasNoDisagreementAndPullbackScoresTheNormalizedFastMove() {
        BarSeries series = RegimeTestSeries.fromLogPrices(numFactory, trendThenPullback());
        MomentumDisagreementIndicator disagreement = new MomentumDisagreementIndicator(new ClosePriceIndicator(series),
                SLOW, FAST);

        assertThat(disagreement.getCountOfUnstableBars()).isEqualTo(SLOW);
        assertThat(disagreement.getValue(SLOW - 1).isNaN()).isTrue();
        assertClose(0, disagreement.getValue(SLOW), 1e-12);
        assertClose(0, disagreement.getValue(60), 1e-12);
        assertClose(Math.sqrt(FAST), disagreement.fastMomentum(60), 1e-9);
        // Bars 61..65 are all -2%: FAST = 5 * -0.02 / (0.02 * sqrt(5)) = -sqrt(5).
        assertClose(-Math.sqrt(FAST), disagreement.fastMomentum(65), 1e-9);
        assertClose(Math.sqrt(FAST), disagreement.getValue(65), 1e-9);
        assertThat(disagreement.getValue(62).doubleValue()).isPositive().isLessThan(Math.sqrt(FAST));
    }

    @Test
    public void fixedPositionDirectionIgnoresBarsWhereTheSlowTrendDisagrees() {
        BarSeries series = RegimeTestSeries.fromLogPrices(numFactory, trendThenPullback());
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        MomentumDisagreementIndicator longPosition = new MomentumDisagreementIndicator(close, SLOW, FAST,
                TradeType.BUY);
        MomentumDisagreementIndicator shortPosition = new MomentumDisagreementIndicator(close, SLOW, FAST,
                TradeType.SELL);

        assertClose(Math.sqrt(FAST), longPosition.getValue(65), 1e-9);
        assertClose(0, shortPosition.getValue(65), 1e-12);
        assertClose(0, shortPosition.getValue(55), 1e-12);
        assertThat(shortPosition.getPositionType()).isEqualTo(TradeType.SELL);
    }

    @Test
    public void downtrendBounceScoresForShorts() {
        double[] logPrices = RegimeTestSeries.cumulate(
                RegimeTestSeries.concat(RegimeTestSeries.constant(60, -0.01), RegimeTestSeries.constant(5, 0.02)));
        BarSeries series = RegimeTestSeries.fromLogPrices(numFactory, logPrices);
        MomentumDisagreementIndicator disagreement = new MomentumDisagreementIndicator(new ClosePriceIndicator(series),
                SLOW, FAST);

        assertClose(0, disagreement.getValue(60), 1e-12);
        assertClose(Math.sqrt(FAST), disagreement.getValue(65), 1e-9);
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        double[] logPrices = RegimeTestSeries.cumulate(RegimeTestSeries.gaussianReturns(7L, 140, 0.01));
        RegimeTestSeries.assertNoLookAhead(logPrices, 90,
                series -> new MomentumDisagreementIndicator(new ClosePriceIndicator(series), SLOW, FAST));
    }

    @Test
    public void undefinedPriceIsNaNWhileInAWindowThenRecovers() {
        double[] closes = new double[30];
        for (int i = 0; i < closes.length; i++) {
            closes[i] = 100 * Math.exp(0.01 * i);
        }
        closes[12] = Double.NaN;
        BarSeries series = RegimeTestSeries.fromCloses(numFactory, closes);
        MomentumDisagreementIndicator disagreement = new MomentumDisagreementIndicator(new ClosePriceIndicator(series),
                10, 3);

        // Returns read only window endpoints; the fast volatility reads every return.
        assertClose(0, disagreement.getValue(11), 1e-12);
        for (int i = 12; i <= 15; i++) {
            assertThat(disagreement.getValue(i).isNaN()).as("NaN at %s", i).isTrue();
        }
        assertClose(0, disagreement.getValue(16), 1e-12);
        assertClose(0, disagreement.getValue(21), 1e-12);
        assertThat(disagreement.getValue(22).isNaN()).isTrue();
        assertClose(0, disagreement.getValue(23), 1e-12);
        assertClose(0, disagreement.getValue(29), 1e-12);
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = RegimeTestSeries.fromLogPrices(numFactory, new double[] { 0, 0 });
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        assertThrows(IllegalArgumentException.class, () -> new MomentumDisagreementIndicator(close, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> new MomentumDisagreementIndicator(close, 5, 5));
        assertThrows(NullPointerException.class, () -> new MomentumDisagreementIndicator((Indicator<Num>) null, 10, 5));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport.serializationSeries(numFactory);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new MomentumDisagreementIndicator(close, 30, 6), 150, 159);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series,
                new MomentumDisagreementIndicator(close, 30, 6, TradeType.SELL), 150, 159);
    }
}
