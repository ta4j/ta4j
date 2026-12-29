## Unreleased

### Fixed

- **Strict rising and falling rules**: `IsRisingRule` and `IsFallingRule` now require every comparison to match when strength is 1 (the default). Previously, 99 changes in the requested direction and one flat bar passed a 100-bar check. An explicit strength of 0.99 still accepts that window.
