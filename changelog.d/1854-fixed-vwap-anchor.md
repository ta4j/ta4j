### Changed

- **Constant-space fixed VWAP anchors (#1854)**. `AnchoredVWAPIndicator` now returns a fixed anchor directly. Previously it cached the same index for every bar, including bars since removed from a bounded series. Cached values are reused while the fixed anchor and the history required by its inputs remain available. When the series evicts the fixed anchor, cached VWAP values, standard deviations and bands now use only the retained bars, just like a fresh calculation. Signal-based anchors are unchanged.
