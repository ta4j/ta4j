## Unreleased

### Fixed

- **Pearson correlation at extreme scales**: `PearsonCorrelationIndicator` now uses scaled, centered samples for full windows when raw moments overflow, variance terms lose precision or their product overflows or underflows. Pearson and the shared double-precision correlation calculation now preserve the spacing between adjacent values before scaling. If a tracked input changes during Pearson calculation, the result is a transient `NaN`. The new protected `CachedIndicator.captureDependencyCheck(int)` also detects changes to registered indirect series. Shared correlation calculations return `NaN` for unrepresentable exact divisions. Rolling updates also account for rounding left by an expired spike. Perfectly correlated inputs could previously give zero, `NaN` or a value outside the interval from -1 to 1. A constant input in a full window or arithmetic the decimal context cannot represent gives `NaN`.
