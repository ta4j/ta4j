/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class LPPLSCalibratorTest {

    @Test
    void recoversKnownParametersFromNoisyPositiveBubble() {
        for (int window : new int[] { 120, 300 }) {
            double[] prices = LPPLSTestFixtures.bubblePrices(window, 2.0, 1);
            LPPLSCalibrator.Fit fit = LPPLSCalibrator.fit(LPPLSTestFixtures.logWindow(prices, window));
            double expectedTc = 1.0 + 2.0 / (window - 1);
            double expectedB = LPPLSTestFixtures.B * Math.pow(window - 1, LPPLSTestFixtures.M);

            assertThat(fit.tc()).as("tc, window %d", window).isCloseTo(expectedTc, within(0.01));
            assertThat(fit.m()).as("m, window %d", window).isCloseTo(LPPLSTestFixtures.M, within(0.05));
            assertThat(fit.omega()).as("omega, window %d", window).isCloseTo(LPPLSTestFixtures.OMEGA, within(0.5));
            assertThat(fit.b()).as("B, window %d", window).isCloseTo(expectedB, within(Math.abs(expectedB) * 0.1));
            assertThat(fit.qualify()).isEqualTo(LPPLSBubble.POSITIVE);
        }
    }

    @Test
    void mirroredSeriesQualifiesAsNegativeBubble() {
        double[] prices = LPPLSTestFixtures.bubblePrices(120, 2.0, -1);
        LPPLSCalibrator.Fit fit = LPPLSCalibrator.fit(LPPLSTestFixtures.logWindow(prices, 120));

        assertThat(fit.b()).isPositive();
        assertThat(fit.qualify()).isEqualTo(LPPLSBubble.NEGATIVE);
    }

    @Test
    void randomWalkDoesNotQualifyAndFitIsDeterministic() {
        double[] logPrices = LPPLSTestFixtures.logWindow(LPPLSTestFixtures.randomWalkPrices(120), 120);

        LPPLSCalibrator.Fit fit = LPPLSCalibrator.fit(logPrices);

        assertThat(fit.qualify()).isNull();
        assertThat(LPPLSCalibrator.fit(logPrices)).isEqualTo(fit);
    }

    @Test
    void filterOneAppliesFrozenBoundsAndSign() {
        // tc = 1.05, m = 0.5, omega = 9 gives 4.4 oscillations; |C| = 0.05 gives
        // damping 1.11.
        LPPLSCalibrator.Fit positive = new LPPLSCalibrator.Fit(1.05, 0.5, 9.0, 0.0, -1.0, 0.03, 0.04, 0.0);
        assertThat(positive.qualify()).isEqualTo(LPPLSBubble.POSITIVE);
        assertThat(positive.criticalTimeOffset()).isCloseTo(0.05, within(1e-12));
        assertThat(new LPPLSCalibrator.Fit(1.05, 0.5, 9.0, 0.0, 1.0, 0.03, 0.04, 0.0).qualify())
                .isEqualTo(LPPLSBubble.NEGATIVE);
        assertThat(new LPPLSCalibrator.Fit(1.05, 0.5, 9.0, 0.0, 0.0, 0.03, 0.04, 0.0).qualify()).isNull();

        // damping m|B|/(omega|C|) = 0.5 / (9 * 0.1) = 0.56 < 0.8
        assertThat(new LPPLSCalibrator.Fit(1.05, 0.5, 9.0, 0.0, -1.0, 0.06, 0.08, 0.0).qualify()).isNull();
        // tc beyond t2 + 0.1dt and before t2 - 0.05dt
        assertThat(new LPPLSCalibrator.Fit(1.11, 0.5, 9.0, 0.0, -1.0, 0.03, 0.04, 0.0).qualify()).isNull();
        assertThat(new LPPLSCalibrator.Fit(0.94, 0.5, 9.0, 0.0, -1.0, 0.03, 0.04, 0.0).qualify()).isNull();
        // m and omega outside [0.01, 1.2] and [2, 25]
        assertThat(new LPPLSCalibrator.Fit(1.05, 1.21, 9.0, 0.0, -1.0, 0.03, 0.04, 0.0).qualify()).isNull();
        assertThat(new LPPLSCalibrator.Fit(1.05, 0.5, 25.5, 0.0, -1.0, 0.003, 0.004, 0.0).qualify()).isNull();
        // omega = 2.5 with tc = 1.1 completes 0.95 < 2.5 oscillations
        LPPLSCalibrator.Fit slow = new LPPLSCalibrator.Fit(1.1, 0.5, 2.5, 0.0, -1.0, 0.03, 0.04, 0.0);
        assertThat(slow.oscillations()).isLessThan(2.5);
        assertThat(slow.qualify()).isNull();
    }
}
