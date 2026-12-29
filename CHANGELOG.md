## Unreleased

### Fixed
- **Money Flow Index no longer depends on the volume unit**: `MoneyFlowIndexIndicator` raised a positive or negative money flow sum below 1 to 1, so windows that trade less than one unit of the quote currency, such as short bars of a pair quoted in BTC, were pulled towards 50, and to exactly 50 when both sums were below 1. It now returns `100 * positive / (positive + negative)`. A window without negative money flow gives exactly 100 and one without positive money flow exactly 0 instead of values close to them; a window without either still gives 50.
