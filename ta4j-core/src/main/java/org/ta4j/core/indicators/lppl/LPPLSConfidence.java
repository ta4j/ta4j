/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import java.util.Objects;

/**
 * Multi-window LPPLS Confidence result at one bar, produced by
 * {@link LPPLSConfidenceScanIndicator}.
 *
 * <p>
 * Confidence is the fraction of the scanned windows ending at the bar whose
 * best fit passes Filter 1 with the requested bubble sign. Critical-time
 * proximity is {@code 1 - clip(median((tc - t2) / dt), 0, 1)} over those
 * qualified fits: {@code 1} means the fitted singularity is at or before the
 * current bar, {@code 0} means it is at least one window length away. Treat it
 * as a proximity feature, never as a date.
 *
 * @param windowCount         number of windows scanned, {@code 0} when the
 *                            result is undefined
 * @param positiveQualified   windows whose fit qualified as a positive bubble
 * @param negativeQualified   windows whose fit qualified as a negative bubble
 * @param positiveTcProximity critical-time proximity of the positive fits,
 *                            {@link Double#NaN} when none qualified
 * @param negativeTcProximity critical-time proximity of the negative fits,
 *                            {@link Double#NaN} when none qualified
 * @since 0.30.2
 */
public record LPPLSConfidence(int windowCount, int positiveQualified, int negativeQualified, double positiveTcProximity,
        double negativeTcProximity) {

    private static final LPPLSConfidence UNDEFINED = new LPPLSConfidence(0, 0, 0, Double.NaN, Double.NaN);

    /**
     * Creates a validated result.
     *
     * @since 0.30.2
     */
    public LPPLSConfidence {
        if (windowCount < 0 || positiveQualified < 0 || negativeQualified < 0
                || (long) positiveQualified + negativeQualified > windowCount) {
            throw new IllegalArgumentException("qualified counts must be non-negative and at most windowCount");
        }
        validateProximity(positiveQualified, positiveTcProximity);
        validateProximity(negativeQualified, negativeTcProximity);
    }

    /**
     * @return the result used for warm-up bars and invalid price windows
     * @since 0.30.2
     */
    public static LPPLSConfidence undefined() {
        return UNDEFINED;
    }

    /**
     * @return {@code true} when at least one window was scanned
     * @since 0.30.2
     */
    public boolean isDefined() {
        return windowCount > 0;
    }

    /**
     * @param bubble bubble direction
     * @return windows that qualified for {@code bubble}
     * @since 0.30.2
     */
    public int qualifiedCount(LPPLSBubble bubble) {
        return Objects.requireNonNull(bubble, "bubble") == LPPLSBubble.POSITIVE ? positiveQualified : negativeQualified;
    }

    /**
     * @param bubble bubble direction
     * @return qualified fraction in {@code [0, 1]}, or {@link Double#NaN} when
     *         undefined
     * @since 0.30.2
     */
    public double confidence(LPPLSBubble bubble) {
        int qualified = qualifiedCount(bubble);
        return isDefined() ? (double) qualified / windowCount : Double.NaN;
    }

    /**
     * @param bubble bubble direction
     * @return critical-time proximity in {@code [0, 1]}, or {@link Double#NaN} when
     *         no fit qualified for {@code bubble}
     * @since 0.30.2
     */
    public double criticalTimeProximity(LPPLSBubble bubble) {
        return Objects.requireNonNull(bubble, "bubble") == LPPLSBubble.POSITIVE ? positiveTcProximity
                : negativeTcProximity;
    }

    private static void validateProximity(int qualified, double proximity) {
        if (qualified == 0) {
            if (!Double.isNaN(proximity)) {
                throw new IllegalArgumentException("proximity must be NaN when no fit qualified");
            }
        } else if (!(proximity >= 0.0 && proximity <= 1.0)) {
            throw new IllegalArgumentException("proximity must be within [0, 1]");
        }
    }
}
