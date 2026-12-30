## Unreleased

### Fixed

- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- **Intraday Intensity Index multiplies by volume**: `IIIIndicator` divided the position of the close within the bar range by the volume, so the busiest bars counted least. It now returns `(2 * close - high - low) / (high - low) * volume`, and zero instead of `NaN` for a bar without a range. The first bar of a series has its own intensity too, instead of always zero.
