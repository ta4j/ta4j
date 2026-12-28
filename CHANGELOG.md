## Unreleased

### Fixed

- **Exits filled over several bars (#1861)**: `calculatePosition` of `CumulativePnL`, `CashFlow` and `Returns` closed the whole position at the first exit fill. It now values each fill at its own bar, with the same values as a curve built from the position.