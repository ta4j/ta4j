## Unreleased


### Added

- **LPPLS bubble Confidence**: `LPPLSConfidenceScanIndicator` fits the log-periodic power law singularity model to every window ending at a bar (Filimonov–Sornette calibration: grid-seeded `(tc, m, ω)` search with an OLS solve for `A, B, C1, C2`, refined by Nelder–Mead) and counts fits that pass the published Filter 1 bounds. `LPPLSConfidenceIndicator` returns the qualified fraction for positive (blow-off top) or negative (capitulation bottom) bubbles, and `LPPLSCriticalTimeProximityIndicator` returns `1 - clip(median((tc - t2) / dt), 0, 1)`. Use `shortScale` (40–120 bars) or `longScale` (125–750 bars) on daily or 4-hour closes; one daily update of both scales costs about 1.2 s per asset single-threaded (`LPPLSConfidenceJmhBenchmark` in ta4j-examples tests). Windows that overlap source warm-up are undefined, even when the reported unstable-bar count reaches the integer limit.


### Changed

- **Pull request correctness watch**: Maintainers can preview the reconciliation queue without running Codex or changing checkpoints. Each pass reserves one of its three slots for the oldest missed merge. The event relay reports whether intake is active, disabled, or limited to a canary; single-PR previews remain available.


### Fixed

- **ConnorsRSI ranks one-bar returns (#1810)**: the percent-rank component of `ConnorsRSIIndicator` ranked price differences in price units. ConnorsRSI ranks the one-day return, the change as a percentage of the previous close (TradingView's CRSI ranks "the current day price change percentage"), so ranks were wrong whenever the price level moved: a 1.5 rise after a jump from 11 to 20 outranked earlier 1-point moves of 10% although it is only a 7.5% return. It now ranks `PercentageChangeIndicator` values; results change whenever the two rankings differ.
- **Exact-decimal process capability sizing and Cpk**: Under an unlimited `DecimalNum` context, `ProcessCapabilityPositionSizer` sizes as `baseAmount * controlLimit / (controlLimit + statistic)` (base 100, limit 3, statistic 1 gives exactly 75) and `ProcessCapabilityCriterion` computes Cpk without intermediate divisions (returns [1, 3] with LSL -1 give exactly 1). Neither throws on a non-terminating intermediate quotient; a Cpk that cannot be represented exactly is NaN.
- **Overflowing cumulative funding is undefined (#1773)**: `FundingCostModel` now returns `NaN` when the running total of individually finite settlements overflows, instead of publishing an infinite holding cost. Scalar evaluation, the range overload's prefix and its per-index costs all apply the rule, and later indexes stay `NaN`. Representable `DecimalNum` totals are unchanged.
- **Exact recorded holding-cost allocations (#1767, TA4J-13)**: Decimal lot shares conserve the signed settlement when each share and the total are exactly representable; unrepresentable shares retain the existing rounding behavior.
- **`ROCIndicator` returns `NaN` for unsupported arithmetic (#1778)**: Rounding failures such as a non-terminating quotient with unlimited `DecimalNum` precision no longer escape `getValue`, and a `DoubleNum` overflow no longer returns infinity. Later representable values are unaffected, and the configured precision and rounding mode are unchanged.
- **VIDYA smooths with its period**: `VIDYAIndicator` ignored `vidyaPeriod` and used `|CMO| / 100` alone as the smoothing constant, so on a steadily rising or falling series it simply returned the price. It now multiplies `|CMO| / 100` by `2 / (vidyaPeriod + 1)`, as in Chande's VIDYA, so its values change. The `VIDYA.csv` test fixture was regenerated from that formula (#1808). A `vidyaPeriod` below 1 is now rejected with `IllegalArgumentException`. It returns `NaN` instead of throwing when a `DecimalNum` context cannot represent `2 / (vidyaPeriod + 1)`, the CMO or a step without rounding, and when a `DoubleNum` step overflows; the next bar with a value restarts from its price, as EMA does.
- **VolumeIndicator** preserves one-bar volumes and recovers rolling totals after overflow, strict decimal rounding failures, or cancellation. Unrepresentable windows return `NaN`. Volume and running-total window rescans also terminate correctly at the maximum logical bar index.
- **Unrepresentable returns on committed capital (#1765)**: `ReturnOnCapitalCriterion` returns `NaN` when profit or return arithmetic is unrepresentable in the active numeric context, including non-terminating unlimited-decimal quotients or strict-context amounts requiring rounding. Exact returns and capital validation are unchanged.

