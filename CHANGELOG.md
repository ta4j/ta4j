## Unreleased

### Fixed

- **Release Javadoc gate**: `BaseTradingRecord.recordHoldingCost` no longer uses the unregistered `@apiNote` tag, whose new Javadoc warning stopped the 0.31.0 publication before anything reached Maven Central.
