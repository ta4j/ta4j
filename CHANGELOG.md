## Unreleased

### Fixed

- **Release badge and changelog ownership**: The README badge follows the latest published GitHub release rather than a prepared candidate. Release preparation moves pending changes into the canonical `release/<version>.md` GitHub release body. Historical changes are archived by version; `CHANGELOG.md` remains the pending change list. The artifact manifest now requires the standard JARs for every declared reactor module rather than relying on a hardcoded module list.
