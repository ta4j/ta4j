## Unreleased

### Fixed

- **Entries and exits filled over several bars (#1861)**: `calculatePosition` of `CumulativePnL`, `CashFlow` and `Returns` booked the whole position at the first entry and exit fill. It now values each fill at its own bar, with the same values as a curve built from the position.