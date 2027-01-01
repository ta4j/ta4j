### Fixed

- **Time in position without closed trades (#1860)**: For a nonempty window with positive duration, `InPositionPercentageCriterion` now returns 1 in multiplicative mode when a record has no closed positions. Decimal, percentage and log returns remain 0.
