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
 * LPPLS critical-time proximity in {@code [0, 1]}:
 * {@code 1 - clip(median((tc - t2) / dt), 0, 1)} over the windows whose fit
 * qualifies for the requested bubble direction.
 *
 * <p>
 * Values near {@code 1} mean the qualified fits place the singularity at or
 * just after the current bar. {@code tc} is poorly identified, so use this only
 * as a proximity feature, never as a date. Bars with no qualified fit, warm-up
 * bars and invalid price windows return {@link org.ta4j.core.num.NaN#NaN}.
 *
 * <p>
 * Build the {@link LPPLSConfidenceScanIndicator} once and pass it to every view
 * so each bar is calibrated only once.
 *
 * @since 0.30.2
 */
public final class LPPLSCriticalTimeProximityIndicator extends CachedIndicator<Num> {

    private final LPPLSConfidenceScanIndicator scanIndicator;
    private final LPPLSBubble bubble;

    /**
     * @param scanIndicator shared multi-window scan
     * @param bubble        bubble direction
     * @since 0.30.2
     */
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The scan is shared on purpose so every view "
            + "reads one cached calibration per bar")
    public LPPLSCriticalTimeProximityIndicator(LPPLSConfidenceScanIndicator scanIndicator, LPPLSBubble bubble) {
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
        double value = result.criticalTimeProximity(bubble);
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
