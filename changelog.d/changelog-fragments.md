### Changed

- **Changelog entries go in `changelog.d/` fragments**: each PR adds its own file under `changelog.d/` instead of editing `CHANGELOG.md`, so changelog entries no longer put open PRs into merge conflict. Release preparation merges the fragments with any entries still under `## Unreleased`, grouped by section, and CI rejects a fragment without a `###` section heading.
