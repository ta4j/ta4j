## Unreleased

### Fixed

- **`ROCIndicator` returns `NaN` for unsupported arithmetic (#1778)**: Rounding failures such as a non-terminating quotient with unlimited `DecimalNum` precision no longer escape `getValue`, and a `DoubleNum` overflow no longer returns infinity. Later representable values are unaffected, and the configured precision and rounding mode are unchanged.
