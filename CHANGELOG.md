## Unreleased

### Fixed
- **Intraday Intensity Index multiplies by volume**: `IIIIndicator` divided the position of the close within the bar range by the volume, so the busiest bars counted least. It now returns `(2 * close - high - low) / (high - low) * volume`, and zero instead of `NaN` for a bar without a range. The first bar of a series has its own intensity too, instead of always zero.
