## Unreleased

### Fixed

- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
- **Time in position without trades in multiplicative mode (#1860)**: `InPositionPercentageCriterion` returned 0 for a trading record without closed positions. It now returns 1, like for any other 0% ratio.
