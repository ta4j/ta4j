/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.MathContext;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.serialization.ComponentSerialization;

class LPPLSConfidenceScanIndicatorTest {

    private static final int MIN_WINDOW = 40;
    private static final int MAX_WINDOW = 120;
    private static final int STEP = 8;
    private static final int LENGTH = 122;
    private static final int LAST = LENGTH - 1;

    @Test
    void positiveBubbleScoresHighPositiveConfidenceAndNearCriticalTime() {
        LPPLSConfidenceScanIndicator scan = scan(LPPLSTestFixtures.bubblePrices(LENGTH, 2.0, 1));

        LPPLSConfidence result = scan.getValue(LAST);

        assertThat(result.windowCount()).isEqualTo(11).isEqualTo(scan.windowCount());
        assertThat(result.confidence(LPPLSBubble.POSITIVE)).isGreaterThanOrEqualTo(0.8);
        assertThat(result.qualifiedCount(LPPLSBubble.NEGATIVE)).isZero();
        assertThat(result.confidence(LPPLSBubble.NEGATIVE)).isZero();
        assertThat(result.criticalTimeProximity(LPPLSBubble.POSITIVE)).isGreaterThan(0.9);
        assertThat(result.criticalTimeProximity(LPPLSBubble.NEGATIVE)).isNaN();
    }

    @Test
    void mirroredSeriesScoresNegativeConfidence() {
        LPPLSConfidence result = scan(LPPLSTestFixtures.bubblePrices(LENGTH, 2.0, -1)).getValue(LAST);

        assertThat(result.confidence(LPPLSBubble.NEGATIVE)).isGreaterThanOrEqualTo(0.8);
        assertThat(result.qualifiedCount(LPPLSBubble.POSITIVE)).isZero();
    }

    @Test
    void usesOnlyBarsUpToTheEvaluatedIndex() {
        double[] prices = LPPLSTestFixtures.bubblePrices(LENGTH, 2.0, 1);
        double[] withCrash = Arrays.copyOf(prices, LENGTH + 20);
        for (int i = LENGTH; i < withCrash.length; i++) {
            withCrash[i] = withCrash[i - 1] * 0.9;
        }

        assertThat(scan(withCrash).getValue(LAST)).isEqualTo(scan(prices).getValue(LAST));
    }

    @Test
    void warmUpAndInvalidPricesAreUndefined() {
        double[] prices = LPPLSTestFixtures.bubblePrices(LENGTH, 2.0, 1);
        LPPLSConfidenceScanIndicator scan = scan(prices);
        assertThat(scan.getCountOfUnstableBars()).isEqualTo(MAX_WINDOW - 1);
        assertThat(scan.getValue(MAX_WINDOW - 2)).isEqualTo(LPPLSConfidence.undefined());
        assertThat(scan.getValue(MAX_WINDOW - 2).confidence(LPPLSBubble.POSITIVE)).isNaN();
        assertThat(scan.getValue(MAX_WINDOW - 1).isDefined()).isTrue();

        prices[LAST - 50] = 0.0;
        assertThat(scan(prices).getValue(LAST).isDefined()).isFalse();
    }

    @Test
    public void sourceWarmUpBeyondTheIndexRangeStaysUndefined() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(10, 2.0, 1));
        SMAIndicator source = new SMAIndicator(new ClosePriceIndicator(series), Integer.MAX_VALUE);
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(source, 10, 10, 1);

        assertThat(scan.getCountOfUnstableBars()).isEqualTo(Integer.MAX_VALUE);
        assertThat(scan.getValue(9)).isEqualTo(LPPLSConfidence.undefined());
    }

    @Test
    void oversizedStepScansOneWindowWithoutOverflow() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(10, 2.0, 1));
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(series, 10, 10, Integer.MAX_VALUE);

        assertThat(scan.windowCount()).isEqualTo(1);
        assertThat(scan.getValue(9).windowCount()).isEqualTo(1);
    }

    @Test
    void unrepresentableDecimalArithmeticDoesNotThrow() {
        BarSeries series = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .withData(1, 1.25, 1.5, 1.75, 2, 2.25, 2.5, 2.75, 2.875, 3)
                .build();
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(series, 10, 10, 1);

        assertThatCode(() -> scan.getValue(9)).doesNotThrowAnyException();
        assertThatCode(() -> new LPPLSConfidenceIndicator(scan, LPPLSBubble.POSITIVE).getValue(9))
                .doesNotThrowAnyException();
    }

    @Test
    @Timeout(30)
    void headAdvanceDuringReadIsNotMisaligned() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(10, 2.0, 1));
        series.setMaximumBarCount(10);
        AtomicBoolean appended = new AtomicBoolean();
        ClosePriceIndicator appendingSource = new ClosePriceIndicator(series) {
            @Override
            public Num getValue(int index) {
                if (appended.compareAndSet(false, true)) {
                    series.barBuilder().closePrice(series.getLastBar().getClosePrice().doubleValue()).add();
                }
                return super.getValue(index);
            }
        };
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(appendingSource, 10, 10, 1);

        assertThat(scan.getValue(9).isDefined()).isFalse();
        assertThat(series.getBeginIndex()).isEqualTo(1);
        assertThat(scan.getValue(10).isDefined()).isTrue();
    }

    @Test
    void scaleFactoriesAndValidation() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(20, 2.0, 1));
        LPPLSConfidenceScanIndicator shortScale = LPPLSConfidenceScanIndicator.shortScale(series);
        LPPLSConfidenceScanIndicator longScale = LPPLSConfidenceScanIndicator.longScale(series);

        assertThat(shortScale.windowCount()).isEqualTo(21);
        assertThat(shortScale.getCountOfUnstableBars()).isEqualTo(119);
        assertThat(longScale.windowCount()).isEqualTo(126);
        assertThat(longScale.getCountOfUnstableBars()).isEqualTo(749);
        assertThatThrownBy(() -> new LPPLSConfidenceScanIndicator(series, 9, 20, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidenceScanIndicator(series, 30, 20, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidenceScanIndicator(series, 10, 20, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidenceScanIndicator(series, 10, 5_001, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidenceScanIndicator(series, 10, 1_010, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void descriptorAndJsonRoundTripsPreserveSettings() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(20, 2.0, 1));
        LPPLSConfidenceScanIndicator original = new LPPLSConfidenceScanIndicator(new ClosePriceIndicator(series), 12,
                18, 3);

        Indicator<?> restored = Indicator.fromJson(series, original.toJson());

        assertThat(restored).isInstanceOf(LPPLSConfidenceScanIndicator.class);
        assertThat(ComponentSerialization.toJson(restored.toDescriptor()))
                .isEqualTo(ComponentSerialization.toJson(original.toDescriptor()));
        assertThat(restored.getValue(19)).isEqualTo(original.getValue(19));
    }

    private static LPPLSConfidenceScanIndicator scan(double[] prices) {
        return new LPPLSConfidenceScanIndicator(LPPLSTestFixtures.series(prices), MIN_WINDOW, MAX_WINDOW, STEP);
    }
}
