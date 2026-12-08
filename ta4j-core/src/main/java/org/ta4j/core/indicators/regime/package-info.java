/*
 * SPDX-License-Identifier: MIT
 */
/**
 * Regime-end hazard components: cheap, causal, per-bar indicators that estimate
 * whether the current trend regime is ending.
 *
 * <p>
 * Each indicator uses only closed bars up to the evaluated index, so its value
 * at index {@code i} is available for decisions on bar {@code i + 1}. Bar
 * counts are timeframe-agnostic: the defaults follow the daily-bar literature,
 * and callers on intraday bars scale them (for example, multiply day counts by
 * 24 for continuously traded 1h crypto bars).
 *
 * <ul>
 * <li>{@link org.ta4j.core.indicators.regime.MomentumDisagreementIndicator}:
 * fast momentum opposing the slow trend (Goulding, Harvey and Mazzoleni).</li>
 * <li>{@link org.ta4j.core.indicators.regime.VolatilityExpansionIndicator} and
 * {@link org.ta4j.core.indicators.regime.VolatilityOfVolatilityIndicator}:
 * short-horizon volatility breaking away from its longer baseline.</li>
 * <li>{@link org.ta4j.core.indicators.regime.EfficiencyDecayIndicator} and
 * {@link org.ta4j.core.indicators.regime.TrendDecelerationIndicator}: a trend
 * losing efficiency and steepness.</li>
 * <li>{@link org.ta4j.core.indicators.forecast.ChangePointProbabilityIndicator}:
 * Bayesian online change-point probability.</li>
 * </ul>
 *
 * <p>
 * Normalize any component for a combiner with
 * {@link org.ta4j.core.indicators.statistics.ZScoreIndicator#ofRolling(org.ta4j.core.Indicator, int)}.
 *
 * @since 0.30.2
 */
package org.ta4j.core.indicators.regime;
