## Unreleased

### Changed

- **Pull request correctness watch**: Maintainers can preview the reconciliation queue without running Codex or changing checkpoints. Each pass reserves one of its three slots for the oldest missed merge. The event relay reports whether intake is active, disabled, or limited to a canary; single-PR previews remain available.
