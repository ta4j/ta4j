## Unreleased

### Changed

- **Constant-space fixed VWAP anchors**: `AnchoredVWAPIndicator` now returns a fixed anchor directly. Previously it cached the same index for every bar, including bars since removed from a bounded series. When the series evicts the fixed anchor, cached VWAP values, standard deviations and bands now use only the retained bars, just like a fresh calculation. Signal-based anchors are unchanged.

### Fixed

- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
