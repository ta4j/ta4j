/*
 * SPDX-License-Identifier: MIT
 */
/**
 * Causal Log-Periodic Power Law (LPPL) fitting and normalized one-step
 * prediction residual indicators. Start with
 * {@link org.ta4j.core.indicators.lppl.LPPLResidualIndicator} for numeric
 * composition and reuse its backing
 * {@link org.ta4j.core.indicators.lppl.LPPLFitIndicator} when diagnostics are
 * also required.
 *
 * <p>
 * For multi-window bubble detection, build one
 * {@link org.ta4j.core.indicators.lppl.LPPLSConfidenceScanIndicator} and read
 * it through {@link org.ta4j.core.indicators.lppl.LPPLSConfidenceIndicator} and
 * {@link org.ta4j.core.indicators.lppl.LPPLSCriticalTimeProximityIndicator}.
 *
 * @since 0.23.1
 */
package org.ta4j.core.indicators.lppl;
