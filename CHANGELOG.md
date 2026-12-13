## Unreleased

### Fixed

- **VIDYA smooths with its period**: `VIDYAIndicator` ignored `vidyaPeriod` and used `|CMO| / 100` alone as the smoothing constant, so on a steadily rising or falling series it simply returned the price. It now multiplies `|CMO| / 100` by `2 / (vidyaPeriod + 1)`, as in Chande's VIDYA, so its values change. The `VIDYA.csv` test fixture was regenerated from that formula (#1808). A `vidyaPeriod` below 1 is now rejected with `IllegalArgumentException`. It returns `NaN` instead of throwing when a `DecimalNum` context cannot represent `2 / (vidyaPeriod + 1)`, the CMO or a step without rounding, and when a `DoubleNum` step overflows; the next bar with a value restarts from its price, as EMA does.
- **`MutualInformationIndicator` returns `NaN` for unsupported arithmetic (#1780)**: With unlimited `DecimalNum` precision, a non-terminating bin width, bin coordinate, probability or logarithm (e.g. `1/3`) no longer escapes `getValue` as `ArithmeticException`. Results the arithmetic can represent, such as constant or independent windows, are unchanged, and the configured precision and rounding mode are unchanged.
