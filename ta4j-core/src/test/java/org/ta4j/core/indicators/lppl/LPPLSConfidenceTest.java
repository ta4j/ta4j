/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LPPLSConfidenceTest {

    @Test
    void reportsFractionsAndProximityPerDirection() {
        LPPLSConfidence result = new LPPLSConfidence(10, 4, 1, 0.75, 0.2);

        assertThat(result.confidence(LPPLSBubble.POSITIVE)).isEqualTo(0.4);
        assertThat(result.confidence(LPPLSBubble.NEGATIVE)).isEqualTo(0.1);
        assertThat(result.criticalTimeProximity(LPPLSBubble.POSITIVE)).isEqualTo(0.75);
        assertThat(result.qualifiedCount(LPPLSBubble.NEGATIVE)).isEqualTo(1);
        assertThat(LPPLSConfidence.undefined().confidence(LPPLSBubble.POSITIVE)).isNaN();
    }

    @Test
    void rejectsInconsistentCounts() {
        assertThatThrownBy(() -> new LPPLSConfidence(2, 2, 1, 0.5, 0.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidence(1, Integer.MAX_VALUE, 1, 0.5, 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidence(2, 0, 0, 0.5, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LPPLSConfidence(2, 1, 0, 1.5, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
