## Unreleased

### Fixed

- **Exact-decimal process capability sizing and Cpk**: Under an unlimited `DecimalNum` context, `ProcessCapabilityPositionSizer` sizes as `baseAmount * controlLimit / (controlLimit + statistic)` (base 100, limit 3, statistic 1 gives exactly 75) and `ProcessCapabilityCriterion` computes Cpk without intermediate divisions (returns [1, 3] with LSL -1 give exactly 1). Neither throws on a non-terminating intermediate quotient; a Cpk that cannot be represented exactly is NaN.
