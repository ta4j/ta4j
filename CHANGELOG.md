## Unreleased

### Fixed

- **Exact recorded holding-cost allocations (#1767, TA4J-13)**: Decimal lot shares conserve the signed settlement when each share and the total are exactly representable; unrepresentable shares retain the existing rounding behavior.
