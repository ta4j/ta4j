### Fixed

- **Volume profile reads during a bar correction (#1873)**: `VolumeProfileIndicator` read each bar's price and volume separately, so replacing a bar mid-scan on a `ConcurrentBarSeries` could pair the old price with the new volume and return or cache a point of control that never existed. `getProfile` and `getValue` now retry until the window was read from one series revision, and return an undefined profile (not cached) when the series keeps changing or a source value is transient.
