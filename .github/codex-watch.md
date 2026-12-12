# Codex correctness watch

The PR event workflow sends only the action, PR number and head SHA. The
worker confirms those fields against GitHub metadata before reviewing a bounded
slice. The first-time contributor approval setting can delay fork events.
Weekly reconciliation checks GitHub metadata and advances up to three changed
or unfinished PRs. It reserves the first slot for the oldest merged PR without
a checkpoint, ordered by merge time, not by its latest activity. Missing
events, merge conflicts and old checkpoints can wait for reconciliation.
PR metadata changes alone do not reach Codex.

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

## Prove the canary before cutover

Keep the existing hourly watch running. Open one maintainer-owned PR with
two small, independent changes suitable for review, and verify the Actions
OpenAI key has an enforced spend limit. Set
`TA4J_CORRECTNESS_WATCH_PREVIEW_PR` to its number, then set
`TA4J_CORRECTNESS_WATCH_MODE` to `preview`. Use a real push to trigger a review.
This mode writes only `canary/<PR>.json` on the checkpoint branch; it cannot
post reviews or create corrective PRs.

1. Record the relay and downstream worker run URLs and the signed state
   commit. Verify `canary/<PR>.json` names that head and worker run and covers
   both changes.
2. Before the relay artifact expires (one day), rerun all jobs of the
   **downstream watch** run without changing the PR head or base. Record the
   attempt and verify the model step and publisher are skipped and the
   checkpoint is unchanged.
3. Push a change to one of the two files. Record the new runs and signed
   checkpoint. Verify the checkpoint names the new head and carries forward
   the unchanged file's coverage while updating coverage of the changed file.

Restore the prior mode and selector, then close the temporary PR and remove
its branch. Retain the signed checkpoint commits as evidence. Manual PR
preview cannot prove checkpoint recovery because it never writes state.
Only after the live proof passes should a maintainer pause the hourly watch,
set the mode to `active`, and remove the preview selector. To roll back active
mode, remove the mode variable and cancel every queued or running watch run
that could publish, including those whose publisher has not yet started.

## Inspect the reconciliation queue or preview one PR

In **Codex correctness watch** → **Run workflow** on `master`, select
`reconcile_preview` and leave `pr` blank. The summary reports how many PRs
are eligible, how many are missed merges, the oldest waiting merge, and
which PRs the next pass would select and why. This works even with the watch
disabled and does not start the worker, call Codex, publish, or write checkpoints.

For a single-PR preview, leave `reconcile_preview` off, enter the PR number,
and leave `preview` on. Once the watch is active, a maintainer can advance
an individual PR without waiting for the weekly pass by turning `preview`
off. That dispatch can publish and write a checkpoint.

The relay summary shows whether downstream intake is disabled, limited to
the designated canary, or active. A successful relay does not mean the
worker reviewed or checkpointed the PR.
