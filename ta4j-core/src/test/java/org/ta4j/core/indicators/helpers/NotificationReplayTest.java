/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.Num;

class NotificationReplayTest {

    @Test
    void rejoinsOnlyStatesThatComputeIdentically() {
        MathContext halfUp = new MathContext(16, RoundingMode.HALF_UP);
        Num decimal = DecimalNum.valueOf(90, halfUp);

        assertThat(NotificationReplay.sameState(decimal, decimal)).isTrue();
        assertThat(NotificationReplay.sameState(null, null)).isTrue();
        assertThat(NotificationReplay.sameState(decimal, null)).isFalse();
        assertThat(NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, halfUp))).isTrue();
        assertThat(
                NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, new MathContext(2, RoundingMode.HALF_UP))))
                .isFalse();
        assertThat(
                NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, new MathContext(16, RoundingMode.DOWN))))
                .isFalse();
        assertThat(NotificationReplay.sameState(decimal, DoubleNum.valueOf(90))).isFalse();
        assertThat(NotificationReplay.sameState(DoubleNum.valueOf(90), DoubleNum.valueOf(90))).isTrue();
    }
}
