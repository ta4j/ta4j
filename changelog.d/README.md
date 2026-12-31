# Changelog fragments

Add your changelog entry as a new file in this folder instead of editing `CHANGELOG.md`. Two PRs never touch the same file, so changelog entries no longer cause merge conflicts.

- Name the file after your issue or PR number plus a short slug, for example `1861-multi-bar-fills.md`. Any unique `*.md` name works.
- Start each group of entries with a `###` section heading. Use `Breaking`, `Added`, `Changed`, `Deprecated`, `Removed`, `Fixed` or `Security` where they fit. One file may hold several sections.
- Write entries as bullets, in the same style as `CHANGELOG.md`.

```markdown
### Fixed

- **Short summary (#1234)**: what changed and why users care.
```

Release preparation merges these fragments with any entries still under `## Unreleased` in `CHANGELOG.md`, grouped by section, writes them to `release/<version>.md`, and deletes the fragments. CI runs `python3 scripts/release/changelog.py check` on every PR; run `python3 scripts/release/changelog.py render` to preview the assembled notes.
