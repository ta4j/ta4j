## Unreleased

### Fixed

- Release Merge Freeze no longer fails at startup on every PR event: it drops the `pull_request_target` trigger that GitHub now blocks by default on public repositories and wakes on PR opens, edits, label changes and closes through an unprivileged Release Freeze Signal workflow instead, with a 30-minute scheduled reconciliation as a fallback.
- **Strict rising and falling rules**: `IsRisingRule` and `IsFallingRule` now require every comparison to match when strength is 1 (the default). Previously, 99 changes in the requested direction and one flat bar passed a 100-bar check. An explicit strength of 0.99 still accepts that window.
