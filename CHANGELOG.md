## Unreleased

### Added

- **LPPLS bubble Confidence**: `LPPLSConfidenceScanIndicator` fits the log-periodic power law singularity model to every window ending at a bar (Filimonov–Sornette calibration: grid-seeded `(tc, m, ω)` search with an OLS solve for `A, B, C1, C2`, refined by Nelder–Mead) and counts fits that pass the published Filter 1 bounds. `LPPLSConfidenceIndicator` returns the qualified fraction for positive (blow-off top) or negative (capitulation bottom) bubbles, and `LPPLSCriticalTimeProximityIndicator` returns `1 - clip(median((tc - t2) / dt), 0, 1)`. Use `shortScale` (40–120 bars) or `longScale` (125–750 bars) on daily or 4-hour closes; one daily update of both scales costs about 1.2 s per asset single-threaded (`LPPLSConfidenceJmhBenchmark` in ta4j-examples tests). Windows that overlap source warm-up are undefined, even when the reported unstable-bar count reaches the integer limit.
