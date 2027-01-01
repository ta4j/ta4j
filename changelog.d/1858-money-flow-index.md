### Fixed

- **Money Flow Index now uses the actual money flows (#1858)**. `MoneyFlowIndexIndicator` no longer rounds flows below one quote-currency unit up to one, which pulled results toward 50. A window with only positive flows returns 100, one with only negative flows returns 0, and one with neither returns 50. Both `DoubleNum` and `DecimalNum` avoid rounding errors left by large flows exiting the window. `DoubleNum` also handles sums of finite flows that exceed the double range.
