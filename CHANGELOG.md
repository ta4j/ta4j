## Unreleased

### Fixed

- **Entries and exits filled over several bars (#1861)**: `calculatePosition` of `CumulativePnL`, `CashFlow` and `Returns` booked the whole position at the first entry and exit fill. It now values each fill at its own bar, with the same values as a curve built from the position.
- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- **Intraday Intensity Index multiplies by volume**: `IIIIndicator` divided the position of the close within the bar range by the volume, so the busiest bars counted least. It now returns `(2 * close - high - low) / (high - low) * volume`, and zero instead of `NaN` for a bar without a range. The first bar of a series has its own intensity too, instead of always zero.
- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
