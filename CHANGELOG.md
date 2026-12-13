## Unreleased

### Changed

- **PR CI Javadoc pre-flight**: the `core-static` lane now runs the release's `production-release` Javadoc build and baseline comparison (`scripts/javadoc-preflight.sh`), so new Javadoc warnings such as unregistered tags fail in the pull request instead of during release publication. The release Javadoc configuration now registers the JDK-standard `@apiNote`, `@implSpec` and `@implNote` tags.

### Fixed

- **Release Javadoc gate**: `BaseTradingRecord.recordHoldingCost` no longer uses the unregistered `@apiNote` tag, whose new Javadoc warning stopped the 0.31.0 publication before anything reached Maven Central.
