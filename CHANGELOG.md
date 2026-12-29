## Unreleased

### Changed

- **Constant-space fixed VWAP anchors**: `AnchoredVWAPIndicator` now returns a fixed anchor directly. Previously it cached the same index for every bar, including bars since removed from a bounded series. When the series evicts the fixed anchor, cached VWAP values, standard deviations and bands now use only the retained bars, just like a fresh calculation. Signal-based anchors are unchanged.
