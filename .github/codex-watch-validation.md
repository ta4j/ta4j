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

The PR-scoped cache holds the checkpoint across fresh runners and rerun
attempts. A full GitHub rerun can replace the previous attempt's artifacts.
Use the run link to record evidence before replaying it. Successful new
heads also publish a checkpoint artifact for inspection or cache recovery,
with 30-day retention. Cache entries can be evicted. Both stores contain
only public PR metadata and the worker receipt. The workflow has no PR
feedback step.
