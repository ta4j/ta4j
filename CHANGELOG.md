## Unreleased

### Added

- **Binned volume profile with POC, VAH and VAL (#1245)**: `VolumeProfileIndicator` builds a volume-at-price histogram over a look-back window (non-positive for the full history), with either a fixed number of rows or a fixed tick size per row, and returns the point of control, value area high or value area low selected by `Level`; `getProfile(index)` returns all three with the bins. The whole volume of a bar goes to its close price, or to the price indicator you pass, and is not spread over the bar's range. Bins include their lower bound; profiles are undefined when distinct bounds or an interior point of control cannot be represented (except for all-equal prices with row-count binning). Point-of-control ties prefer the lower price, and the value area grows bin by bin from the point of control to 70% of the volume. `VolumeProfileKDEIndicator` remains the smoothed alternative.

### Changed

- **Cached reads on a shared series no longer block each other (#1825)**: every `CachedIndicator.getValue` asks its series for a change snapshot, and `BaseBarSeries.getBarSeriesChangeSnapshot` took the series monitor for it, so threads evaluating indicators on one shared series queued even when the series never changed. The series now publishes an immutable snapshot of its current state with each mutation, and a call with the current revision returns it without the monitor; older and unknown revisions still take it. With 16 threads on one `BaseBarSeries`, each with its own warmed `SMAIndicator`, cached reads went from about 9 million to over 3,000 million per second, with one thread from about 73 to 247 million. `ConcurrentBarSeries` keeps its read lock, which still limits its parallel reads. Each mutation allocates 40 bytes more. Values and snapshots are unchanged.

### Fixed

- **Positions without an entry (#1872)**: `calculatePosition` of `CumulativePnL`, `CashFlow` and `Returns` threw a `NullPointerException` for a position with no entry, such as an empty record's current position. It again leaves the curve unchanged.
- **Entries and exits filled over several bars (#1861)**: `calculatePosition` of `CumulativePnL`, `CashFlow` and `Returns` booked the whole position at the first entry and exit fill. It now values each fill at its own bar, with the same values as a curve built from the position.
- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- **Intraday Intensity Index multiplies by volume**: `IIIIndicator` divided the position of the close within the bar range by the volume, so the busiest bars counted least. It now returns `(2 * close - high - low) / (high - low) * volume`, and zero instead of `NaN` for a bar without a range. The first bar of a series has its own intensity too, instead of always zero.
- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
