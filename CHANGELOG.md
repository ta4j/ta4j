## Unreleased


### Added

- **LPPLS bubble Confidence**: `LPPLSConfidenceScanIndicator` fits the log-periodic power law singularity model to every window ending at a bar (Filimonov–Sornette calibration: grid-seeded `(tc, m, ω)` search with an OLS solve for `A, B, C1, C2`, refined by Nelder–Mead) and counts fits that pass the published Filter 1 bounds. `LPPLSConfidenceIndicator` returns the qualified fraction for positive (blow-off top) or negative (capitulation bottom) bubbles, and `LPPLSCriticalTimeProximityIndicator` returns `1 - clip(median((tc - t2) / dt), 0, 1)`. Use `shortScale` (40–120 bars) or `longScale` (125–750 bars) on daily or 4-hour closes; one daily update of both scales costs about 1.2 s per asset single-threaded (`LPPLSConfidenceJmhBenchmark` in ta4j-examples tests). Windows that overlap source warm-up are undefined, even when the reported unstable-bar count reaches the integer limit.


### Changed

- **Pull request correctness watch**: Maintainers can preview the reconciliation queue without running Codex or changing checkpoints. Each pass reserves one of its three slots for the oldest missed merge. The event relay reports whether intake is active, disabled, or limited to a canary; single-PR previews remain available.


### Fixed

- **ConnorsRSI ranks one-bar returns (#1810)**: the percent-rank component of `ConnorsRSIIndicator` ranked price differences in price units. ConnorsRSI ranks the one-day return, the change as a percentage of the previous close (TradingView's CRSI ranks "the current day price change percentage"), so ranks were wrong whenever the price level moved: a 1.5 rise after a jump from 11 to 20 outranked earlier 1-point moves of 10% although it is only a 7.5% return. It now ranks `PercentageChangeIndicator` values; results change whenever the two rankings differ.
- **Exact-decimal process capability sizing and Cpk**: Under an unlimited `DecimalNum` context, `ProcessCapabilityPositionSizer` sizes as `baseAmount * controlLimit / (controlLimit + statistic)` (base 100, limit 3, statistic 1 gives exactly 75) and `ProcessCapabilityCriterion` computes Cpk without intermediate divisions (returns [1, 3] with LSL -1 give exactly 1). Neither throws on a non-terminating intermediate quotient; a Cpk that cannot be represented exactly is NaN.
- **Exact recorded holding-cost allocations (#1767, TA4J-13)**: Decimal lot shares conserve the signed settlement when each share and the total are exactly representable; unrepresentable shares retain the existing rounding behavior.
- **VIDYA smooths with its period**: `VIDYAIndicator` ignored `vidyaPeriod` and used `|CMO| / 100` alone as the smoothing constant, so on a steadily rising or falling series it simply returned the price. It now multiplies `|CMO| / 100` by `2 / (vidyaPeriod + 1)`, as in Chande's VIDYA, so its values change. The `VIDYA.csv` test fixture was regenerated from that formula (#1808). A `vidyaPeriod` below 1 is now rejected with `IllegalArgumentException`. It returns `NaN` instead of throwing when a `DecimalNum` context cannot represent `2 / (vidyaPeriod + 1)`, the CMO or a step without rounding, and when a `DoubleNum` step overflows; the next bar with a value restarts from its price, as EMA does.
- **Recorded holding costs agree across scalar and range evaluation (#1782)**: The range overload of a trading record's recorded holding-cost model added a running total of the visible settlements to each modeled cost, while the indexed overload added the settlements one at a time. At finite `DecimalNum` precision the two could differ: with `MathContext(2, HALF_UP)`, modeled cost `99` and settlements `+0.6` then `-0.4`, the indexed cost was `100` but the range reported `99`. Both overloads now share the chronological fold of the indexed overload, so `CumulativePnL` and `CashFlow` ranges see the same costs as `Position.getHoldingCost(index)`.
- **VolumeIndicator** preserves one-bar volumes and recovers rolling totals after overflow, strict decimal rounding failures, or cancellation. Unrepresentable windows return `NaN`. Volume and running-total window rescans also terminate correctly at the maximum logical bar index.
- **Unrepresentable returns on committed capital (#1765)**: `ReturnOnCapitalCriterion` returns `NaN` when profit or return arithmetic is unrepresentable in the active numeric context, including non-terminating unlimited-decimal quotients or strict-context amounts requiring rounding. Exact returns and capital validation are unchanged.

