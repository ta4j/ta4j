## Unreleased

### Fixed

- **Unrepresentable returns on committed capital (#1765)**: `ReturnOnCapitalCriterion` returns `NaN` when profit or return arithmetic is unrepresentable in the active numeric context, including non-terminating unlimited-decimal quotients or strict-context amounts requiring rounding. Exact returns and capital validation are unchanged.
