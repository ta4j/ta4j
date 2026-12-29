## Unreleased

- `CorrelationCoefficientIndicator` no longer returns values slightly outside [-1, 1] because of floating-point rounding (for example, a self-correlation of 1.00000003). (#1711)
