/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import static org.ta4j.core.num.NaN.NaN;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.num.Num;

/**
 * Positive- or negative-bubble LPPLS Confidence in {@code [0, 1]}: the fraction
 * of scanned windows ending at the bar whose fit qualifies for the requested
 * bubble direction.
 *
 * <p>
 * Use {@link LPPLSBubble#POSITIVE} (blow-off top risk) for long positions and
 * {@link LPPLSBubble#NEGATIVE} (capitulation bottom risk) for short positions.
 * Warm-up bars and invalid price windows return
 * {@link org.ta4j.core.num.NaN#NaN}.
 *
 * <p>
 * Build the {@link LPPLSConfidenceScanIndicator} once and pass it to every view
 * so each bar is calibrated only once.
 *
 * @since 0.30.2
 */
public final class LPPLSConfidenceIndicator extends CachedIndicator<Num> {

    private final LPPLSConfidenceScanIndicator scanIndicator;
    private final LPPLSBubble bubble;

    /**
     * @param scanIndicator shared multi-window scan
     * @param bubble        bubble direction
     * @since 0.30.2
     */
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The scan is shared on purpose so every view "
            + "reads one cached calibration per bar")
    public LPPLSConfidenceIndicator(LPPLSConfidenceScanIndicator scanIndicator, LPPLSBubble bubble) {
        super(Objects.requireNonNull(scanIndicator, "scanIndicator"));
        this.scanIndicator = scanIndicator;
        this.bubble = Objects.requireNonNull(bubble, "bubble");
    }

    @Override
    protected Num calculate(int index) {
        if (index < getCountOfUnstableBars()) {
            return NaN;
        }
        LPPLSConfidence result = scanIndicator.getValue(index);
        double value = result.confidence(bubble);
        return Double.isFinite(value) ? getBarSeries().numFactory().numOf(value) : NaN;
    }

    /**
     * @return shared multi-window scan
     * @since 0.30.2
     */
    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "Returns the shared scan so callers can reuse "
            + "its cached calibrations")
    public LPPLSConfidenceScanIndicator getScanIndicator() {
        return scanIndicator;
    }

    /**
     * @return bubble direction
     * @since 0.30.2
     */
    public LPPLSBubble getBubble() {
        return bubble;
    }

    /**
     * @return unstable bars of the scan
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return scanIndicator.getCountOfUnstableBars();
    }
}
