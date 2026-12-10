/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import java.util.SplittableRandom;

import org.ta4j.core.BarSeries;
import org.ta4j.core.mocks.MockBarSeriesBuilder;

/**
 * Deterministic synthetic LPPLS price paths with known parameters plus seeded
 * Gaussian log-price noise. Times are in bars; the critical time sits
 * {@code criticalOffset} bars after the last bar.
 */
final class LPPLSTestFixtures {

    static final double M = 0.5;
    static final double OMEGA = 9.0;
    /** Power-law loading per bar^m; negative for a positive bubble. */
    static final double B = -0.08;
    static final double C1 = 0.0035;
    static final double C2 = 0.0020;
    static final double NOISE = 0.005;
    static final long SEED = 1246L;

    private LPPLSTestFixtures() {
    }

    /**
     * @param length         bars
     * @param criticalOffset critical time minus the last bar index, in bars
     * @param sign           {@code 1} for a positive bubble, {@code -1} for its
     *                       mirror image (a negative bubble)
     * @return prices
     */
    static double[] bubblePrices(int length, double criticalOffset, int sign) {
        SplittableRandom random = new SplittableRandom(SEED);
        double criticalTime = length - 1 + criticalOffset;
        double[] prices = new double[length];
        for (int i = 0; i < length; i++) {
            double dt = criticalTime - i;
            double power = Math.pow(dt, M);
            double logDt = Math.log(dt);
            double logPrice = B * power + C1 * power * Math.cos(OMEGA * logDt) + C2 * power * Math.sin(OMEGA * logDt);
            prices[i] = Math.exp(4.0 + sign * logPrice + NOISE * gaussian(random));
        }
        return prices;
    }

    /** Geometric random walk with no bubble structure. */
    static double[] randomWalkPrices(int length) {
        SplittableRandom random = new SplittableRandom(SEED);
        double[] prices = new double[length];
        double logPrice = 4.0;
        for (int i = 0; i < length; i++) {
            logPrice += 0.02 * gaussian(random);
            prices[i] = Math.exp(logPrice);
        }
        return prices;
    }

    static BarSeries series(double[] prices) {
        return new MockBarSeriesBuilder().withData(prices).build();
    }

    static double[] logWindow(double[] prices, int window) {
        double[] logPrices = new double[window];
        double reference = Math.log(prices[prices.length - 1]);
        for (int i = 0; i < window; i++) {
            logPrices[i] = Math.log(prices[prices.length - window + i]) - reference;
        }
        return logPrices;
    }

    private static double gaussian(SplittableRandom random) {
        // Box-Muller keeps the sequence defined by SplittableRandom alone.
        double u1 = random.nextDouble();
        double u2 = random.nextDouble();
        return Math.sqrt(-2.0 * Math.log(1.0 - u1)) * Math.cos(2.0 * Math.PI * u2);
    }
}
