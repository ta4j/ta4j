## Unreleased

### Fixed

- **ConnorsRSI ranks one-bar returns (#1810)**: the percent-rank component of `ConnorsRSIIndicator` ranked price differences in price units. ConnorsRSI ranks the one-day return, the change as a percentage of the previous close (TradingView's CRSI ranks "the current day price change percentage"), so ranks were wrong whenever the price level moved: a 1.5 rise after a jump from 11 to 20 outranked earlier 1-point moves of 10% although it is only a 7.5% return. It now ranks `PercentageChangeIndicator` values; results change whenever the two rankings differ.
