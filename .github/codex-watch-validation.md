# Codex watch validation

This workflow probes the GitHub-to-Codex path on the maintainer-owned
`feature/codex-watch-validation` branch. The existing correctness watch continues
to handle reviews and remediation. The probe only processes public PR metadata
and uses read-only GitHub access.

Open a draft PR from the validation branch to `master` and wait for the
**Codex watch validation** check. Inspect its checkpoint artifact for the run ID
and head. Push another commit and compare its receipt with the first checkpoint.
Replay the successful GitHub Actions run on the same head and base to test
duplicate handling while keeping the PR in draft. The replay should succeed with
the Codex and artifact upload steps skipped.

Each checkpoint is a GitHub Actions artifact with 30-day retention. It contains
only the PR number, event action, head and base, run ID, and worker receipt. Use the run's
GitHub link when recording evidence. The workflow has no PR feedback step.
