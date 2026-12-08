/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.serialization.ComponentSerialization;

class LPPLSCriticalTimeProximityIndicatorTest {

    @Test
    void exposesMedianProximityAndNaNWithoutQualifiedFits() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(62, 2.0, 1));
        LPPLSConfidenceScanIndicator scan = new LPPLSConfidenceScanIndicator(series, 40, 60, 10);
        LPPLSCriticalTimeProximityIndicator positive = new LPPLSCriticalTimeProximityIndicator(scan,
                LPPLSBubble.POSITIVE);

        assertThat(positive.getCountOfUnstableBars()).isEqualTo(59);
        assertThat(positive.getValue(58).isNaN()).isTrue();
        assertThat(positive.getValue(61).doubleValue())
                .isEqualTo(scan.getValue(61).criticalTimeProximity(LPPLSBubble.POSITIVE))
                .isGreaterThan(0.9);
        assertThat(new LPPLSCriticalTimeProximityIndicator(scan, LPPLSBubble.NEGATIVE).getValue(61).isNaN()).isTrue();
    }

    @Test
    void jsonRoundTripPreservesScanAndBubble() {
        BarSeries series = LPPLSTestFixtures.series(LPPLSTestFixtures.bubblePrices(22, 2.0, 1));
        LPPLSCriticalTimeProximityIndicator original = new LPPLSCriticalTimeProximityIndicator(
                new LPPLSConfidenceScanIndicator(series, 12, 20, 4), LPPLSBubble.POSITIVE);

        Indicator<?> restored = Indicator.fromJson(series, original.toJson());

        assertThat(ComponentSerialization.toJson(restored.toDescriptor()))
                .isEqualTo(ComponentSerialization.toJson(original.toDescriptor()));
    }
}
