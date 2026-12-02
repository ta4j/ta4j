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
authoritative. Patches beyond the comparison or per-file size limit stay incomplete. Unchanged oversized patches do not repeatedly invoke Codex. The state branch is public and must contain only public
identifiers, hashes, disposition and coverage metadata. It is not tied to
Actions artifact or cache expiry. The baseline file identifies the unfinished
prior coverage and does not count it as reviewed.

A non-active deployment previews one PR using **Codex correctness watch** →
**Run workflow**, with `preview` set and ref `master`. The dedicated #1760
branch also previews this worker on commit updates without publishing. For a live cutover exercise, set `TA4J_CORRECTNESS_WATCH_PREVIEW_PR` to
one designated canary PR number and set `TA4J_CORRECTNESS_WATCH_MODE` to
`preview`. Real events for that PR may persist one isolated record under
`canary/<PR>.json` on the checkpoint branch. This mode suppresses every
review and corrective PR write. Verify the event, checkpoint recovery on a
new head and same-head replay. After the hourly task is paused, set the mode
to `active` and remove the preview selector. Remove the mode variable and
cancel every queued or running correctness-watch workflow that could publish to roll back, including runs whose publisher has yet to start.
