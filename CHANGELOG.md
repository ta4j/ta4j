## Unreleased

### Fixed

- `VolumeIndicator` preserves one-bar volumes and recovers rolling totals after overflow, strict decimal rounding failures, or cancellation. Unrepresentable windows return `NaN`. Volume and running-total window rescans also terminate correctly at the maximum logical bar index.
