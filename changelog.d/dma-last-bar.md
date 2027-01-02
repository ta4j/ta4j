### Fixed

- **Displaced moving average reaches the last bar**: `DMAIndicator` with a zero or negative displacement returned the average of the second-to-last bar where the average of the last bar was due. With displacement 0 the newest value now equals `SMAIndicator`.
