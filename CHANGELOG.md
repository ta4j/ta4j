## Unreleased

### Fixed

- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
- **Money Flow Index no longer depends on the volume unit**: `MoneyFlowIndexIndicator` raised a positive or negative money flow sum below 1 to 1, so windows that trade less than one unit of the quote currency, such as short bars of a pair quoted in BTC, were pulled towards 50, and to exactly 50 when both sums were below 1. It now returns `100 * positive / (positive + negative)`. A window without negative money flow gives exactly 100 and one without positive money flow exactly 0 instead of values close to them; a window without either still gives 50. With `DoubleNum` and `DecimalNum` the window sums are now built from additions only, so a large flow that leaves the window no longer leaves a rounding error behind. With `DoubleNum`, a sum beyond the double range no longer gives a wrong value or `NaN`.
