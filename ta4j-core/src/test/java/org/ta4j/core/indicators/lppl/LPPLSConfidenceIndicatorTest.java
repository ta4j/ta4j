/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.serialization.ComponentSerialization;
import org.ta4j.core.serialization.IndicatorSerialization;

class LPPLSConfidenceIndicatorTest {

    @Test
    void exposesScanConfidenceForEachBubbleDirection() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(62, 2.0, 1));
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(series, 40, 60, 10);
        LPPLSConfidenceIndicator positive = new LPPLSConfidenceIndicator(scan, LPPLSBubble.POSITIVE);
        LPPLSConfidenceIndicator negative = new LPPLSConfidenceIndicator(scan, LPPLSBubble.NEGATIVE);

        assertThat(positive.getCountOfUnstableBars()).isEqualTo(59);
        assertThat(positive.getValue(58).isNaN()).isTrue();
        assertThat(positive.getValue(59).doubleValue()).isEqualTo(scan.getValue(59).confidence(LPPLSBubble.POSITIVE));
        assertThat(positive.getValue(61).doubleValue()).isEqualTo(scan.getValue(61).confidence(LPPLSBubble.POSITIVE))
                .isGreaterThan(0.5);
        assertThat(negative.getValue(61).isZero()).isTrue();
        assertThat(positive.getScanIndicator()).isSameAs(scan);
        assertThat(positive.getBubble()).isEqualTo(LPPLSBubble.POSITIVE);
    }

    @Test
    void descriptorAndJsonRoundTripsPreserveScanAndBubble() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(22, 2.0, -1));
        LPPLSConfidenceIndicator original = new LPPLSConfidenceIndicator(
                new LPPLSConfidenceScanIndicator(series, 12, 20, 4), LPPLSBubble.NEGATIVE);

        Indicator<?> fromDescriptor = IndicatorSerialization.fromDescriptor(series, original.toDescriptor());
        Indicator<?> fromJson = Indicator.fromJson(series, original.toJson());

        for (Indicator<?> restored : new Indicator<?>[] { fromDescriptor, fromJson }) {
            assertThat(ComponentSerialization.toJson(restored.toDescriptor()))
                    .isEqualTo(ComponentSerialization.toJson(original.toDescriptor()));
            assertThat(((Num) restored.getValue(21)).doubleValue()).isEqualTo(original.getValue(21).doubleValue());
        }
    }
}
