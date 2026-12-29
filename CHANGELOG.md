## Unreleased

### Fixed
- **Time in position without trades in multiplicative mode (#1860)**: `InPositionPercentageCriterion` returned 0 for a trading record without closed positions. It now returns 1, like for any other 0% ratio.
