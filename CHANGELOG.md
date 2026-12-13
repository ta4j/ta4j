## Unreleased

### Fixed

- **VIDYA smooths with its period**: `VIDYAIndicator` ignored `vidyaPeriod` and used `|CMO| / 100` alone as the smoothing constant, so on a steadily rising or falling series it simply returned the price. It now multiplies `|CMO| / 100` by `2 / (vidyaPeriod + 1)`, as in Chande's VIDYA, so its values change. The `VIDYA.csv` test fixture was regenerated from that formula (#1808). A `vidyaPeriod` below 1 is now rejected with `IllegalArgumentException`. It returns `NaN` instead of throwing when a `DecimalNum` context cannot represent `2 / (vidyaPeriod + 1)`, the CMO or a step without rounding, and when a `DoubleNum` step overflows; the next bar with a value restarts from its price, as EMA does.
