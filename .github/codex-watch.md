# Codex correctness watch

The PR event workflow sends only the action, PR number and head SHA. The
worker confirms those fields against GitHub metadata before reviewing a bounded
slice. The first-time contributor approval setting can delay fork events.
Weekly reconciliation checks GitHub metadata and advances up to three changed
or unfinished PRs. Missing events, merge conflicts and old checkpoints can
wait for reconciliation. PR metadata changes alone do not reach Codex.

The worker uses a fresh read-only Codex session. It does not check out or
execute a contributor head. The publisher validates the latest head and
checkpoint, submits only non-blocking COMMENT reviews, and limits corrective
writes to watch-owned branches. Corrective commits must be GitHub-verified.
Static corrections with a concrete regression test may open as draft PRs.
The repository's Actions settings govern CI for those PRs. A later maintainer
must review, validate and merge them.

The `automation/codex-watch-state` branch stores one small JSON file per PR.
It is the coverage checkpoint, with reviewed inputs and links to published
GitHub evidence. GitHub reviews, linked corrective PRs and thread status are
authoritative. The state branch is public and must contain only public
identifiers, hashes, disposition and coverage metadata. It is not tied to
Actions artifact or cache expiry. The baseline file identifies the unfinished
prior coverage and does not count it as reviewed.

A non-active deployment previews one PR using **Codex correctness watch** →
**Run workflow**, with `preview` set and ref `master`. The dedicated #1760
branch also previews this worker on commit updates without publishing. Verify
production event and checkpoint behavior and the source and remediation policy
before replacing the hourly watch. Set the repository Actions variable
`TA4J_CORRECTNESS_WATCH_MODE` to `active` when production is ready. Remove the
variable and cancel any in-flight publisher jobs to roll back the deployment.
