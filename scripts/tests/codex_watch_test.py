#!/usr/bin/env python3
"""Isolated correctness watch regressions. No network or model calls."""

import io
import json
import sys
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch
from urllib.parse import parse_qsl
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import codex_watch as watch


class CorrectnessWatchTests(unittest.TestCase):
    head = "a" * 40
    base = "b" * 40

    def setUp(self):
        self.discovery_since = watch.discovery_since
        self.enterContext(patch.object(watch, "discovery_since", return_value=watch.ROLLOUT))

    def item(self, **updates):
        return {
            "number": 17, "state": "open", "draft": False,
            "head": {"sha": self.head, "ref": "fork-branch", "repo": {"id": 81}},
            "base": {"sha": self.base, "ref": "master", "repo": {"id": 82, "full_name": watch.REPO}},
        } | updates

    def run_info(self, **updates):
        return {"id": 37, "event": "pull_request", "conclusion": "success", "path": watch.RELAY,
                "head_repository": {"id": 81}, "head_sha": self.head, "head_branch": "fork-branch"} | updates

    def archive(self, name, body):
        result = io.BytesIO()
        with zipfile.ZipFile(result, "w") as archive:
            archive.writestr(name, body)
        return result.getvalue()

    def test_relay_rejects_spoofed_repo_and_stale_head(self):
        signal = {"pr": 17, "head": self.head, "action": "opened"}
        self.assertTrue(watch.from_relay(self.run_info(), signal, self.item()))
        self.assertFalse(watch.from_relay(self.run_info(head_repository={"id": 99}), signal, self.item()))
        self.assertFalse(watch.from_relay(self.run_info(head_sha=self.base), signal, self.item()))
        self.assertFalse(watch.from_relay(self.run_info(path="other.yml"), signal, self.item()))

    def test_untrusted_metadata_is_read_as_one_bounded_file(self):
        artifact = {"artifacts": [{"id": 41, "expired": False, "size_in_bytes": 200}]}
        signal = {"pr": 17, "head": self.head, "action": "opened"}
        with patch.object(watch, "api", return_value=artifact):
            with patch.object(watch.subprocess, "check_output",
                              return_value=self.archive("signal.json", json.dumps(signal))):
                self.assertEqual(signal, watch.relay_signal(self.run_info()))
            with patch.object(watch.subprocess, "check_output",
                              return_value=self.archive("../signal.json", json.dumps(signal))):
                self.assertIsNone(watch.relay_signal(self.run_info()))
            with patch.object(watch.subprocess, "check_output",
                              return_value=self.archive("signal.json", json.dumps(signal | {"pr": True}))):
                self.assertIsNone(watch.relay_signal(self.run_info()))

    def test_incremental_coverage_changes_only_for_changed_inputs(self):
        prior = {"covered": {"same": "1", "changed": "1"}, "base_ref": "master", "dependencies": {"path": "1"}}
        manifest = {"same": "1", "changed": "2", "new": "1"}
        self.assertEqual(["changed", "new"], watch.pending_files(manifest, prior, {"path": "1"}, "master"))
        self.assertEqual(list(manifest), watch.pending_files(manifest, prior, {"path": "2"}, "master"))
        self.assertEqual(list(manifest), watch.pending_files(manifest, prior, {"path": "1"}, "different"))

    def test_replay_is_silent_but_reconciliation_can_continue_partial_coverage(self):
        record = watch.facts(self.item()) | {"complete": False}
        with patch.object(watch, "old_state", return_value=record), patch.object(watch, "rows") as fetch:
            self.assertIsNone(watch.prepare(self.item(), "synchronize"))
            fetch.assert_not_called()

    def test_changed_line_anchors_only_additions(self):
        code = "@@ -10,3 +12,4 @@\n context\n-previous\n+fix\n+next\n end"
        self.assertFalse(watch.changed_right_line(code, 12))
        self.assertTrue(watch.changed_right_line(code, 13))
        self.assertTrue(watch.changed_right_line(code, 14))
        self.assertFalse(watch.changed_right_line(code, 15))

    def test_checkout_never_publishes_in_validation_mode(self):
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/codex-watch.yml").read_text()
        publish_input = workflow.split("      publish: >-", 1)[1]
        self.assertNotIn("'pull_request'", publish_input)
        self.assertIn("== 'active'", publish_input)
        worker = (Path(__file__).resolve().parents[2] / ".github/workflows/codex-watch-worker.yml").read_text()
        review, publish = worker.split("\n  publish:\n", 1)
        self.assertIn("if: (inputs.publish || inputs.canary)", publish)
        self.assertIn("pull-requests: write", publish)
        self.assertNotIn("pull-requests: write", review)

    def test_creates_no_feedback_if_no_finding(self):
        current = watch.facts(self.item())
        record = {"pr": current, "prior": {}, "covered": {}, "dependencies": {}, "manifest": {}, "probe": False}
        with patch.object(watch, "pr", return_value=self.item()), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "save_state") as saved, patch.object(watch, "review") as review, \
             patch.object(watch, "correction") as fix, patch.object(watch, "write_summary") as summary, \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "712"}):
            watch.publish(record, None)
            self.assertTrue(saved.call_args.args[1]["complete"])
            self.assertEqual(712, saved.call_args.args[1]["run"])
            review.assert_not_called()
            fix.assert_not_called()
            summary.assert_not_called()

    def test_canary_writes_only_an_isolated_checkpoint(self):
        current = watch.facts(self.item())
        record = {"pr": current, "prior": {}, "covered": {}, "dependencies": {}, "manifest": {}, "probe": True}
        result = {"route": "fix", "root": "window-overflow", "covered": [], "dependencies": []}
        with patch.object(watch, "pr", return_value=self.item()), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "save_state") as saved, patch.object(watch, "review") as review, \
             patch.object(watch, "correction") as fix, patch.object(watch, "write_summary") as summary, \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "712"}):
            watch.publish(record, result, canary=True)
            self.assertTrue(saved.call_args.args[2])
            self.assertEqual("canary/17.json", watch.state_path(17, canary=True))
            self.assertEqual({}, saved.call_args.args[1]["links"])
            review.assert_not_called()
            fix.assert_not_called()
            summary.assert_not_called()

    def test_publish_ignores_stale_head(self):
        snapshot = watch.facts(self.item()) | {"head": self.base}
        with patch.object(watch, "pr", return_value=self.item()), patch.object(watch, "save_state") as save:
            watch.publish({"pr": snapshot, "prior": {}}, None)
            save.assert_not_called()

    def test_checkpoint_retries_if_another_pr_advances_the_branch(self):
        state = {"head": self.head, "complete": True}
        with patch.object(watch, "ref", side_effect=[self.base, self.base, self.head, self.head]), \
             patch.object(watch, "graph_commit", side_effect=[watch.GitHubError("stale"), "commit"]) as commit:
            watch.save_state(17, state)
        second_branch, second_parent, _, changed_files = commit.call_args.args
        self.assertEqual(watch.STATE, second_branch)
        self.assertEqual(self.head, second_parent)
        self.assertEqual({"pr/17.json"}, set(changed_files))
        self.assertEqual(state, json.loads(changed_files["pr/17.json"]))

    def test_publication_is_always_non_blocking_and_idempotent(self):
        result = {"root": "window-overflow",
                  "finding": {"severity": "P2", "problem": "bad window", "trigger": "empty input",
                              "expected": "NaN", "actual": "throws", "impact": "backtest fails",
                              "correction": "guard input", "regression": "assert NaN",
                              "path": "Foo.java", "line": 6}}
        file = {"filename": "Foo.java", "patch": "@@ -5 +5,2 @@\n context\n+change"}
        with patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "api", return_value={"html_url": "https://example.test/review"}) as post:
            watch.review(17, self.head, result, [file])
        payload = post.call_args.kwargs["payload"]
        self.assertEqual("COMMENT", payload["event"])
        self.assertEqual(self.head, payload["commit_id"])
        self.assertEqual(6, payload["comments"][0]["line"])
        existing = {"user": {"login": "github-actions[bot]"}, "body": payload["body"],
                    "html_url": "https://example.test/review"}
        with patch.object(watch, "rows", return_value=[existing]), patch.object(watch, "api") as post:
            self.assertEqual(existing["html_url"], watch.review(17, self.head, result, [file]))
            post.assert_not_called()

    def test_review_can_be_followed_by_one_corrective_pr_after_merge(self):
        item = self.item(merged=True, state="closed")
        current = watch.facts(item)
        review_link = "https://github.com/ta4j/ta4j/pull/17#pullrequestreview-123"
        fix_link = "https://github.com/ta4j/ta4j/pull/117"
        prior = {"links": {"window-overflow": {"review:17": review_link}}}
        record = {"pr": current, "prior": prior, "covered": {}, "dependencies": {},
                  "manifest": {}, "maintainer": False, "approved": False}
        result = {"route": "fix", "root": "window-overflow", "covered": [], "dependencies": [], "fallback": "",
                  "finding": {"severity": "P2", "problem": "bad window", "trigger": "empty input",
                              "expected": "NaN", "actual": "throws", "impact": "backtest fails",
                              "correction": "guard input", "regression": "assert NaN"}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "save_state") as saved, patch.object(watch, "correction", return_value=fix_link) as fix, \
             patch.object(watch, "write_summary"), patch.object(watch, "correction_dispositions", return_value={}), \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "712"}):
            watch.publish(record, result)
            fixed = saved.call_args.args[1]
            self.assertEqual({"review:17": review_link, "fix": fix_link}, fixed["links"]["window-overflow"])
            fix.assert_called_once()
            record["prior"] = fixed
            with patch.object(watch, "old_state", return_value=fixed):
                watch.publish(record, result)
            fix.assert_called_once()

    def test_directions_are_literal_workflow_outputs(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "outputs"
            with patch.dict(watch.os.environ, {"GITHUB_OUTPUT": str(path)}):
                watch.emit("numbers", [17])
                watch.emit("direction", "remediation")
                watch.emit("probe", False)
            self.assertEqual(["numbers=[17]", "direction=remediation", "probe=false"], path.read_text().splitlines())

    def test_terminal_noop_preserves_coverage_and_stops_consuming_queue_slots(self):
        item = self.item(state="closed")
        prior = watch.facts(self.item()) | {"complete": True, "covered": {"A.java": "fingerprint"}}
        with patch.object(watch, "old_state", return_value=prior), patch.object(watch, "seed_data", return_value={}):
            record = watch.prepare(item, "closed")
            self.assertFalse(record["probe"])
            with patch.object(watch, "pr", return_value=item), patch.object(watch, "save_state") as save, \
                 patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "712"}):
                watch.publish(record, None)
        stored = save.call_args.args[1]
        self.assertEqual(prior["covered"], stored["covered"])
        self.assertEqual("closed", stored["state"])
        self.assertTrue(stored["terminal"])
        with patch.object(watch, "old_state", return_value=stored), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "api", return_value=[item]), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "checkpoint_numbers", return_value=set()):
            self.assertEqual([], watch.reconcile_candidates())

    def test_merge_does_not_discard_unfinished_coverage(self):
        item = self.item(state="closed", merged=True, author_association="NONE", user={"login": "contributor"})
        first = {"filename": "A.java", "sha": self.head, "status": "modified", "patch": "+a"}
        second = {"filename": "B.java", "sha": self.base, "status": "modified", "patch": "+b"}
        prior = watch.facts(self.item()) | {"complete": False, "covered": watch.fingerprints([first])}
        with patch.object(watch, "old_state", return_value=prior), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[first, second]), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base):
            record = watch.prepare(item, "closed")
        self.assertEqual(["B.java"], [change["filename"] for change in record["changes"]])
        self.assertEqual(prior["covered"], record["covered"])
        self.assertFalse(record["complete"])
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "save_state") as saves, patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "713"}):
            watch.publish(record, {"route": "none", "covered": [], "dependencies": []})
            self.assertFalse(saves.call_args.args[1]["complete"])

    def test_fix_forward_agreement_requires_an_affirmative_maintainer_comment(self):
        comment = {"body": "Please proceed with a fix-forward.", "html_url": "https://example.test/comment",
                   "author_association": "MEMBER", "user": {"login": "maintainer"}}
        self.assertEqual(comment["html_url"], watch.fix_forward_agreement([comment]))
        self.assertIsNone(watch.fix_forward_agreement([comment | {"author_association": "CONTRIBUTOR"}]))
        self.assertIsNone(watch.fix_forward_agreement([comment | {"body": "Please proceed with a fix-forward if approved."}]))
        self.assertIsNone(watch.fix_forward_agreement([comment | {"body": "> Please proceed with a fix-forward."}]))
        self.assertIsNone(watch.fix_forward_agreement([comment, comment | {"body": "Do not proceed with fix-forward."}]))
        self.assertIsNone(watch.fix_forward_agreement([comment | {"body": "```\nPlease proceed with a fix-forward.\n```"}]))
        item = self.item()
        record = {"pr": watch.facts(item), "prior": {}, "covered": {}, "dependencies": {}, "manifest": {},
                  "maintainer": False, "approved": False, "fix_forward": comment["html_url"]}
        result = {"route": "fix", "root": "window-overflow", "covered": [], "dependencies": [], "fallback": "",
                  "finding": {"severity": "P2", "problem": "bad window", "trigger": "empty input",
                              "expected": "NaN", "actual": "throws", "impact": "backtest fails",
                              "correction": "guard input", "regression": "assert NaN"}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "rows", return_value=[comment]), patch.object(watch, "save_state"), \
             patch.object(watch, "correction", return_value="https://example.test/fix") as fix, \
             patch.object(watch, "write_summary"), patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "714"}):
            watch.publish(record, result)
            fix.assert_called_once()

    def test_accumulated_slices_retain_dependency_hashes(self):
        item = self.item()
        directory = "ta4j-core/src/main/java/org/ta4j/core/"
        earlier = {f"{directory}Earlier{i}.java": str(i) for i in range(16)}
        additional = f"{directory}Next.java"
        record = {"pr": watch.facts(item), "prior": {}, "covered": {}, "dependencies": earlier, "manifest": {}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "dependency_fingerprint", return_value="new contents"), patch.object(watch, "save_state") as save, \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "715"}):
            watch.publish(record, {"route": "none", "covered": [], "dependencies": [additional]})
        self.assertEqual(earlier | {additional: "new contents"}, save.call_args.args[1]["dependencies"])

    def test_linked_remediation_routes_feedback_only_at_the_confirmed_head(self):
        branch = f"{watch.FIX_PREFIX}pr-17-window"
        target = {"number": 117, "state": "OPEN", "headRefOid": self.head, "headRefName": branch}
        target_pr = self.item(number=117, user={"login": "github-actions[bot]"})
        target_pr["head"] |= {"ref": branch, "repo": {"id": 82, "full_name": watch.REPO}}
        record = {"related": {"linked_prs": [target]}}
        result = {"target_pr": 117}
        with patch.object(watch, "related_evidence", return_value={"linked_prs": [target]}), \
             patch.object(watch, "pr", return_value=target_pr), patch.object(watch, "snapshot_files", return_value=[]), \
             patch.object(watch, "review", return_value="review") as post:
            self.assertEqual("review", watch.linked_review(17, record, result))
            post.assert_called_once_with(117, self.head, result, [])
        with patch.object(watch, "related_evidence", return_value={"linked_prs": [target | {"headRefOid": self.base}]}), \
             patch.object(watch, "review") as post:
            self.assertIsNone(watch.linked_review(17, record, result))
            self.assertIsNone(watch.linked_review(17, record, {"target_pr": 118}))
            post.assert_not_called()

    def test_non_inline_review_uses_real_newlines(self):
        result = {"root": "window", "finding": {"path": "", "line": 0, "severity": "P2",
                  "problem": "Window overflow", "trigger": "Empty input", "expected": "NaN",
                  "actual": "Throws", "impact": "Backtest fails", "correction": "Guard input",
                  "regression": "Assert NaN"}}
        with patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "api", return_value={"html_url": "https://example.test/review"}) as api:
            watch.review(17, self.head, result, [])
        body = api.call_args.kwargs["payload"]["body"]
        self.assertTrue(body.endswith("Assert NaN\n\n<!-- ta4j-codex-watch:window -->"))

    def test_linked_review_rejects_other_branches_before_loading_a_target(self):
        for branch in ("feature/cross-reference", f"{watch.FIX_PREFIX}pr-99-window"):
            target = {"number": 117, "state": "OPEN", "headRefOid": self.head, "headRefName": branch}
            record = {"related": {"linked_prs": [target]}}
            with patch.object(watch, "pr") as read, patch.object(watch, "review") as post:
                self.assertIsNone(watch.linked_review(17, record, {"target_pr": 117}))
                read.assert_not_called()
                post.assert_not_called()

    def test_manifest_uses_immutable_compare_coordinates(self):
        with patch.object(watch, "api", return_value={"files": []}) as api:
            self.assertEqual([], watch.snapshot_files({"base": self.base, "head": self.head}))
            api.assert_called_once_with(f"compare/{self.base}...{self.head}")
        with self.assertRaises(ValueError):
            watch.snapshot_files({"base": "master", "head": self.head})

    def test_blocked_and_short_comparisons_stay_incomplete_without_a_model_run(self):
        item = self.item(changed_files=2)
        large = {"filename": "Big.java", "sha": self.head, "status": "modified", "patch": "x" * (watch.PATCH_LIMIT + 1)}
        with patch.object(watch, "old_state", return_value={}), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[large]):
            record = watch.prepare(item, "synchronize")
        self.assertFalse(record["probe"])
        self.assertTrue(record["capped"])
        self.assertEqual(watch.fingerprints([large]), record["blocked"])
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "save_state") as save, patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "716"}):
            watch.publish(record, None)
        stored = save.call_args.args[1]
        self.assertFalse(stored["complete"])
        self.assertFalse(stored["remaining"])
        with patch.object(watch, "old_state", return_value=stored), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "api", return_value=[]), patch.object(watch, "rows", return_value=[item]), \
             patch.object(watch, "checkpoint_numbers", return_value=set()):
            self.assertEqual([], watch.reconcile_candidates())

    def test_same_snapshot_reconciles_completed_corrective_pr_without_model(self):
        item = self.item()
        prior = watch.facts(item) | {"complete": True, "links": {"window": {"fix": "https://example.test"}},
                                    "dispositions": {"window": "open"}}
        with patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "correction_dispositions", return_value={"window": "merged"}):
            record = watch.prepare(item, "reconcile")
        self.assertFalse(record["probe"])
        self.assertEqual({"window": "merged"}, record["dispositions"])

    def test_recovery_accepts_only_exact_signed_correction_commit(self):
        files = {"Foo.java": "corrected"}
        commit = {"commit": {"verification": {"verified": True}},
                  "parents": [{"sha": self.base}], "files": [{"filename": "Foo.java"}]}
        with patch.object(watch, "api", return_value=commit), patch.object(watch, "file_at", return_value="corrected"):
            self.assertTrue(watch.verified_correction(self.head, self.base, files))
        with patch.object(watch, "api", return_value=commit | {"commit": {"verification": {"verified": False}}}):
            self.assertFalse(watch.verified_correction(self.head, self.base, files))
        with patch.object(watch, "api", return_value=commit | {"parents": [{"sha": self.head}]}):
            self.assertFalse(watch.verified_correction(self.head, self.base, files))
        with patch.object(watch, "api", return_value=commit | {"files": commit["files"] + [{"filename": "Extra.java"}]}):
            self.assertFalse(watch.verified_correction(self.head, self.base, files))

    def test_approval_must_still_be_effective_at_the_reviewed_head(self):
        review = {"author_association": "MEMBER", "user": {"login": "maintainer"},
                  "state": "APPROVED", "commit_id": self.head}
        self.assertTrue(watch.effective_approval([review], self.head))
        self.assertFalse(watch.effective_approval([review], self.base))
        self.assertFalse(watch.effective_approval([review, review | {"state": "DISMISSED"}], self.head))
        self.assertFalse(watch.effective_approval([review, review | {"state": "CHANGES_REQUESTED"}], self.head))

    def test_reconciliation_recovers_an_older_merged_checkpoint(self):
        item = self.item(merged=True, state="closed")
        prior = watch.facts(self.item()) | {"complete": False, "run": 4}
        with patch.object(watch, "checkpoint_numbers", return_value={17}), patch.object(watch, "api", return_value=[]), \
             patch.object(watch, "rows", return_value=[]), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "old_state", return_value=prior), patch.object(watch, "pr", return_value=item) as pr:
            self.assertEqual([17], watch.reconcile_candidates())
            pr.assert_called_once_with(17)

    def test_linked_review_has_a_distinct_receipt_from_source_review(self):
        item = self.item()
        repo_url = "https://github.com/ta4j/ta4j/pull/"
        source = repo_url + "17#pullrequestreview-123"
        target = repo_url + "117#pullrequestreview-456"
        prior = {"links": {"window": {"review:17": source}}}
        record = {"pr": watch.facts(item), "prior": prior, "covered": {}, "dependencies": {},
                  "manifest": {}, "maintainer": False, "approved": False}
        result = {"route": "review", "target_pr": 117, "root": "window", "covered": [],
                  "dependencies": [], "fallback": "",
                  "finding": {"severity": "P2", "problem": "window", "trigger": "empty",
                              "expected": "NaN", "actual": "throws", "impact": "backtest fails",
                              "correction": "guard input", "regression": "assert NaN"}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "save_state") as save, patch.object(watch, "linked_review", return_value=target) as review, \
             patch.object(watch, "write_summary"), patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "717"}):
            watch.publish(record, result)
            recorded = save.call_args.args[1]
            self.assertEqual({"review:17": source, "review:117": target}, recorded["links"]["window"])
            with patch.object(watch, "old_state", return_value=recorded):
                watch.publish(record | {"prior": recorded}, result)
            review.assert_called_once()

    def test_base_move_keeps_invalidating_without_dependency_evidence(self):
        item = self.item(author_association="MEMBER", user={"login": "owner"})
        change = {"filename": "A.java", "sha": self.head, "status": "modified", "patch": "+a"}
        covered = watch.fingerprints([change])
        prior = watch.facts(item) | {"base": "c" * 40, "complete": True, "covered": covered}
        for old in (prior, prior | {"dependencies": {"pom.xml": "same"},
                                    "dependency_unknown": ["A.java"]}):
            with patch.object(watch, "old_state", return_value=old), patch.object(watch, "seed_data", return_value={}), \
                 patch.object(watch, "snapshot_files", return_value=[change]), patch.object(watch, "rows", return_value=[]), \
                 patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base), \
                 patch.object(watch, "dependency_fingerprint", return_value="same"):
                record = watch.prepare(item, "synchronize")
            self.assertTrue(record["probe"])
            self.assertEqual({}, record["covered"])
            self.assertEqual(["A.java"], [part["filename"] for part in record["changes"]])

    def test_completed_closed_pr_with_pending_publication_is_reconciled(self):
        item = self.item(state="closed", author_association="MEMBER", user={"login": "owner"})
        prior = watch.facts(item) | {"retry": True, "complete": True, "terminal": False, "run": 4}
        with patch.object(watch, "checkpoint_numbers", return_value=set()), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "api", return_value=[item]), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "seed_data", return_value={}), patch.object(watch, "related_evidence", return_value={}), \
             patch.object(watch, "ref", return_value=self.base):
            self.assertEqual([17], watch.reconcile_candidates())
            self.assertTrue(watch.prepare(item, "reconcile")["probe"])

    def test_fork_cannot_opt_out_with_a_corrective_looking_branch(self):
        item = self.item(author_association="NONE", user={"login": "contributor"})
        item["head"]["ref"] = f"{watch.FIX_PREFIX}pr-99-window"
        item["head"]["repo"] |= {"full_name": "contributor/ta4j"}
        change = {"filename": "A.java", "sha": self.head, "status": "modified", "patch": "+a"}
        self.assertEqual((17, "synchronize"), watch.relay_destination(item, "synchronize"))
        self.assertEqual((17, "closed"), watch.relay_destination(item | {"state": "closed"}, "closed"))
        with patch.object(watch, "checkpoint_numbers", return_value=set()), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "api", return_value=[]), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "rows", return_value=[item]):
            self.assertEqual([17], watch.reconcile_candidates())
        with patch.object(watch, "old_state", return_value={}), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[change]), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base):
            self.assertTrue(watch.prepare(item, "synchronize")["probe"])

    def test_owned_correction_closure_routes_to_source(self):
        item = self.item(number=117, state="closed", user={"login": "github-actions[bot]"})
        item["head"] |= {"ref": f"{watch.FIX_PREFIX}pr-17-window", "repo": {"id": 82, "full_name": watch.REPO}}
        self.assertEqual(17, watch.correction_source(item))
        self.assertIsNone(watch.relay_destination(item, "synchronize"))
        self.assertEqual((17, "remediation"), watch.relay_destination(item, "closed"))
        self.assertIsNone(watch.prepare(item, "synchronize"))

    def test_fallback_can_deliver_an_assignment_without_publishable_finding_fields(self):
        item = self.item()
        record = {"pr": watch.facts(item), "prior": {}, "covered": {}, "dependencies": {}, "manifest": {}}
        result = {"route": "fallback", "root": "needs-design", "finding": {}, "covered": [],
                  "dependencies": [], "fallback": "Confirm the window contract and open a signed fix with JUnit evidence."}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "save_state") as state, patch.object(watch, "write_summary") as summary, \
             patch.object(watch, "review") as post, patch.object(watch, "correction") as fix, \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "718"}):
            watch.publish(record, result)
            new_state = state.call_args.args[1]
            self.assertIn(result["fallback"], summary.call_args.args[0])
            self.assertIn("\nExact head:", summary.call_args.args[0])
            post.assert_not_called()
            fix.assert_not_called()
            self.assertIn("fallback", new_state["links"]["needs-design"])
            with patch.object(watch, "old_state", return_value=new_state):
                watch.publish(record | {"prior": new_state}, result)
            summary.assert_called_once()

    def test_unrecorded_dependency_paths_do_not_hide_non_java_base_changes(self):
        script = "scripts/release/release_helpers.sh"
        item = self.item(author_association="MEMBER", user={"login": "owner"})
        change = {"filename": "A.java", "sha": self.head, "status": "modified", "patch": "+a", "patch_complete": True}
        record = {"pr": watch.facts(item), "prior": {}, "covered": {}, "dependencies": {},
                  "manifest": watch.fingerprints([change]), "changes": [change]}
        result = {"route": "none", "covered": ["A.java"], "dependencies": ["pom.xml", script]}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value={}), \
             patch.object(watch, "dependency_fingerprint", side_effect=lambda path, base: path), \
             patch.object(watch, "save_state") as save, patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "719"}):
            watch.publish(record, result)
        state = save.call_args.args[1]
        self.assertEqual({"pom.xml", script}, state["dependencies"].keys())
        self.assertEqual([], state["dependency_unknown"])
        with patch.object(watch, "dependency_fingerprint", side_effect=lambda path, base: "changed" if path == script else path):
            deps = watch.base_dependencies(state, "c" * 40)
        self.assertEqual(["A.java"], watch.pending_files(record["manifest"], state, deps, "master"))
        self.assertFalse(watch.repository_path("../foreign.txt"))

    def test_merged_pr_remains_eligible_until_all_prior_reviewed_roots_are_reconciled(self):
        item = self.item(state="closed", merged=True, author_association="NONE", user={"login": "contributor"})
        source = "https://github.com/ta4j/ta4j/pull/17#pullrequestreview-"
        prior = {"links": {"a": {"review:17": source + "1"}, "b": {"review:17": source + "2"}}}
        record = {"pr": watch.facts(item), "prior": prior, "covered": {}, "dependencies": {},
                  "manifest": {}, "maintainer": False, "approved": False}
        result = {"route": "fix", "root": "a", "covered": [], "dependencies": [], "fallback": "",
                  "finding": {"severity": "P2", "problem": "Window", "trigger": "empty", "expected": "NaN",
                              "actual": "throws", "impact": "backtest fails", "correction": "guard input", "regression": "Assert NaN"}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "correction_dispositions", return_value={}), patch.object(watch, "save_state") as save, \
             patch.object(watch, "correction", return_value="https://github.com/ta4j/ta4j/pull/117"), \
             patch.object(watch, "write_summary"), patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "720"}):
            watch.publish(record, result)
        pending = save.call_args.args[1]
        self.assertTrue(pending["complete"])
        self.assertFalse(pending["terminal"])
        self.assertEqual(["b"], pending["pending_roots"])
        with patch.object(watch, "old_state", return_value=pending), patch.object(watch, "checkpoint_numbers", return_value=set()), \
             patch.object(watch, "api", return_value=[item]), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "seed_data", return_value={}), patch.object(watch, "snapshot_files", return_value=[]), \
             patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base), \
             patch.object(watch, "correction_dispositions", return_value={"a": "open"}):
            self.assertEqual([17], watch.reconcile_candidates())
            self.assertTrue(watch.prepare(item, "reconcile")["probe"])

    def test_closing_unmerged_correction_rechecks_the_root_once_without_reopening(self):
        item = self.item(state="closed", merged=True, author_association="NONE", user={"login": "contributor"})
        current = watch.facts(item)
        prior = current | {"complete": True, "terminal": True, "links": {
            "window": {"fix": "https://github.com/ta4j/ta4j/pull/117"}},
            "dispositions": {"window": "open"}}
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "correction_dispositions", return_value={"window": "closed"}), \
             patch.object(watch, "save_state") as save:
            disposition = watch.prepare(item, "remediation")
            self.assertFalse(disposition["probe"])
            watch.publish(disposition, None)
        queued = save.call_args.args[1]
        self.assertEqual(["window"], queued["closure_recheck"])
        self.assertFalse(queued["terminal"])
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=queued), \
             patch.object(watch, "correction_dispositions", return_value={"window": "closed"}), \
             patch.object(watch, "checkpoint_numbers", return_value=set()), patch.object(watch, "api", return_value=[item]), \
             patch.object(watch, "rows", return_value=[]), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[]), patch.object(watch, "related_evidence", return_value={}), \
             patch.object(watch, "ref", return_value=self.base):
            self.assertEqual([17], watch.reconcile_candidates())
            record = watch.prepare(item, "reconcile")
            self.assertTrue(record["probe"])
            self.assertEqual("window", record["recheck_root"])
            result = {"route": "fix", "root": "window", "covered": [], "dependencies": [], "fallback": "",
                      "finding": {"severity": "P2", "problem": "Window", "trigger": "empty", "expected": "NaN",
                                  "actual": "throws", "impact": "backtest fails", "correction": "guard input",
                                  "regression": "Assert NaN"}}
            with patch.object(watch, "save_state") as state, patch.object(watch, "correction") as fix, \
                 patch.object(watch, "write_summary") as summary, patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "721"}):
                watch.publish(record, result)
                fix.assert_not_called()
                summary.assert_called_once()
            resolved = state.call_args.args[1]
            self.assertEqual([], resolved["closure_recheck"])
            self.assertTrue(resolved["terminal"])
            self.assertIn("closure_fallback", resolved["links"]["window"])
            self.assertEqual(prior["links"]["window"]["fix"], resolved["links"]["window"]["fix"])
            with patch.object(watch, "old_state", return_value=resolved):
                self.assertIsNone(watch.prepare(item, "reconcile"))

    def test_merged_or_accepted_fix_does_not_enqueue_recheck(self):
        prior = {"dispositions": {"window": "open"}}
        self.assertEqual(set(), watch.closed_corrections(prior, {"window": "merged"}))
        self.assertEqual(set(), watch.closed_corrections(prior | {"reconciled_roots": ["window"]}, {"window": "closed"}))

    def test_reconciliation_revisits_covered_open_findings_only_with_authority(self):
        item = self.item(author_association="NONE", user={"login": "contributor"})
        prior = watch.facts(item) | {"complete": True, "pending_roots": ["window"], "run": 4}
        with patch.object(watch, "checkpoint_numbers", return_value=set()), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "api", return_value=[]), patch.object(watch, "rows", return_value=[item]), \
             patch.object(watch, "seed_data", return_value={}), patch.object(watch, "snapshot_files", return_value=[]), \
             patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base):
            with patch.object(watch, "fix_forward_authority", return_value=(False, None)):
                self.assertEqual([], watch.reconcile_candidates())
                self.assertIsNone(watch.prepare(item, "reconcile"))
            for approval, agreement in ((True, None), (False, "https://example.test/agreement")):
                with patch.object(watch, "fix_forward_authority", return_value=(approval, agreement)), \
                     patch.object(watch, "rows", side_effect=lambda path: [item] if path.startswith("pulls?") else []):
                    self.assertEqual([17], watch.reconcile_candidates())
                    record = watch.prepare(item, "reconcile")
                    self.assertTrue(record["probe"])
                    self.assertEqual(approval, record["approved"])
                    self.assertEqual(agreement, record["fix_forward"])
                    self.assertIsNone(watch.prepare(item, "synchronize"))

    def test_merge_after_new_head_never_seals_old_complete_coverage(self):
        item = self.item(state="closed", merged=True, author_association="NONE", user={"login": "contributor"})
        current = watch.facts(item)
        original = {"filename": "A.java", "sha": "d" * 40, "status": "modified", "patch": "+old"}
        latest = original | {"sha": self.head, "patch": "+new"}
        prior = current | {"head": "c" * 40, "state": "open", "complete": True,
                           "covered": watch.fingerprints([original])}
        with patch.object(watch, "old_state", return_value=prior), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[latest]) as comparison, \
             patch.object(watch, "rows", return_value=[]), patch.object(watch, "related_evidence", return_value={}), \
             patch.object(watch, "ref", return_value=self.base):
            record = watch.prepare(item, "closed")
        comparison.assert_called_once_with(current)
        self.assertTrue(record["probe"])
        self.assertFalse(record["complete"])
        self.assertFalse(record.get("seal_terminal", False))
        self.assertEqual(watch.fingerprints([latest]), record["manifest"])

    def test_completed_open_pr_retries_a_transient_publication_after_fallback(self):
        item = self.item(author_association="NONE", user={"login": "contributor"})
        current = watch.facts(item)
        prior = current | {"complete": True, "retry": True, "retry_root": "window",
                           "links": {"window": {"fallback": "https://github.com/ta4j/ta4j/actions/runs/111"}}}
        approval = {"author_association": "MEMBER", "user": {"login": "maintainer"},
                    "state": "APPROVED", "commit_id": self.head}
        with patch.object(watch, "old_state", return_value=prior), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[]), patch.object(watch, "rows", return_value=[approval]), \
             patch.object(watch, "related_evidence", return_value={}), patch.object(watch, "ref", return_value=self.base):
            record = watch.prepare(item, "reconcile")
        self.assertTrue(record["probe"])
        with patch.object(watch, "pr", return_value=item), patch.object(watch, "old_state", return_value=prior), \
             patch.object(watch, "save_state") as state, patch.object(watch, "correction", return_value="https://example.test/fix") as fix, \
             patch.object(watch, "rows", return_value=[approval]), patch.object(watch, "write_summary"), \
             patch.dict(watch.os.environ, {"GITHUB_RUN_ID": "722"}):
            watch.publish(record, {"route": "none", "covered": [], "dependencies": []})
            self.assertTrue(state.call_args.args[1]["retry"])
            result = {"route": "fix", "root": "window", "covered": [], "dependencies": [], "fallback": "",
                      "finding": {"severity": "P2", "problem": "Window", "trigger": "empty", "expected": "NaN",
                                  "actual": "throws", "impact": "backtest fails", "correction": "guard input", "regression": "Assert NaN"}}
            watch.publish(record, result)
            fix.assert_called_once()
            self.assertFalse(state.call_args.args[1]["retry"])
            self.assertIsNone(state.call_args.args[1]["retry_root"])

    def test_repository_configuration_cannot_be_a_corrective_edit(self):
        record = {"pr": {"number": 17}, "master": self.base}
        result = {"root": "regression", "finding": {"problem": "Example"},
                  "edits": [{"path": ".github/workflows/ci.yml", "before": "original", "after": "changed"}]}
        with patch.object(watch, "api", return_value=[]), patch.object(watch, "ref", return_value=self.base), \
             patch.object(watch, "create_ref") as create:
            self.assertIsNone(watch.correction(record, result))
            create.assert_not_called()


    after = "2026-12-03T00:00:00Z"

    def merged(self, number=17, merged_at=after, **updates):
        return self.item(number=number, state="closed", merged_at=merged_at, user={"login": "contributor"},
                         author_association="NONE") | updates

    def issue(self, item):
        return {"number": item["number"], "updated_at": item.get("merged_at") or self.after,
                "user": item["user"], "pull_request": {"merged_at": item.get("merged_at")}}

    def issues(self, *pages):
        def api(path, **_):
            if path.startswith("issues?"):
                page = int(dict(part.split("=") for part in path.split("?", 1)[1].split("&"))["page"])
                return pages[page - 1] if page <= len(pages) else []
            return []
        return api

    def reconcile(self, api, items, checkpoints=None, seeds=None, states=None, run=watch.reconcile_candidates):
        checkpoints = set() if checkpoints is None else checkpoints
        seeds = {} if seeds is None else seeds
        states = {} if states is None else states
        with patch.object(watch, "api", side_effect=api), patch.object(watch, "rows", return_value=[]), \
             patch.object(watch, "checkpoint_numbers", return_value=checkpoints), \
             patch.object(watch, "seed_data", return_value=seeds), \
             patch.object(watch, "old_state", side_effect=lambda number, canary=False: states.get(number, {})), \
             patch.object(watch, "pr", side_effect=lambda number: items[number]):
            return run()

    def test_missed_merged_pr_is_discovered_and_reviewed_by_reconciliation(self):
        item = self.merged()
        self.assertEqual([17], self.reconcile(self.issues([self.issue(item)]), {17: item}))
        change = {"filename": "A.java", "sha": self.head, "status": "modified", "patch": "+a"}
        with patch.object(watch, "old_state", return_value={}), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files", return_value=[change]) as snapshot, \
             patch.object(watch, "rows", return_value=[]), patch.object(watch, "related_evidence", return_value={}), \
             patch.object(watch, "ref", return_value=self.base):
            record = watch.prepare(item, "reconcile")
        snapshot.assert_called_once()
        self.assertTrue(record["probe"])
        self.assertEqual(watch.fingerprints([change]), record["manifest"])

    def test_oldest_missed_merge_takes_one_slot_regardless_of_update_order(self):
        later = "2026-12-04T00:00:00Z"
        items = {1: self.merged(1, "2026-11-01T00:00:00Z"),
                 2: self.merged(2, "2026-11-01T00:00:00Z"),
                 3: self.merged(3, later), 25: self.merged(25), 26: self.merged(26)}
        api = self.issues([self.issue(items[25]) | {"updated_at": "2026-12-05T00:00:00Z"},
                           self.issue(items[3]), self.issue(items[26])])
        seeds = {"1": {}, "2": {}, "25": {}}
        self.assertEqual([25, 1, 2], self.reconcile(api, items, seeds=seeds))

        with tempfile.TemporaryDirectory() as directory:
            summary = Path(directory) / "summary"
            output = Path(directory) / "output"
            with patch.object(sys, "argv", ["codex-watch", "reconcile-preview"]), \
                 patch.dict(watch.os.environ, {"GITHUB_STEP_SUMMARY": str(summary), "GITHUB_OUTPUT": str(output)}):
                self.reconcile(api, items, seeds=seeds, run=watch.main)
            self.assertEqual("numbers=[]\n", output.read_text())
            self.assertIn("Eligible PRs: 5\nEligible merged PRs without checkpoints: 3\n"
                          f"Oldest waiting merge: #25 ({self.after})", summary.read_text())
            self.assertEqual([
                "- [#25](https://github.com/ta4j/ta4j/pull/25): oldest missed merge (reserved slot)",
                "- [#1](https://github.com/ta4j/ta4j/pull/1): unfinished baseline",
                "- [#2](https://github.com/ta4j/ta4j/pull/2): unfinished baseline",
            ], [line for line in summary.read_text().splitlines() if line.startswith("- ")])

    def test_empty_reconciliation_preview_does_not_schedule_a_worker(self):
        with tempfile.TemporaryDirectory() as directory:
            summary = Path(directory) / "summary"
            output = Path(directory) / "output"
            with patch.object(sys, "argv", ["codex-watch", "reconcile-preview"]), \
                 patch.dict(watch.os.environ, {"GITHUB_STEP_SUMMARY": str(summary), "GITHUB_OUTPUT": str(output)}):
                self.reconcile(self.issues([]), {}, run=watch.main)
            self.assertEqual("numbers=[]\n", output.read_text())
            self.assertIn("Eligible PRs: 0\nEligible merged PRs without checkpoints: 0\n"
                          "Oldest waiting merge: none\n\nPRs selected for the next pass:\n- None\n",
                          summary.read_text())

    def test_completed_checkpoint_prevents_duplicate_discovery_review(self):
        item = self.merged()
        stored = watch.facts(item) | {"complete": True, "terminal": True, "run": 3}
        self.assertEqual([], self.reconcile(self.issues([self.issue(item)]), {17: item}, {17}, states={17: stored}))
        with patch.object(watch, "old_state", return_value=stored), patch.object(watch, "seed_data", return_value={}), \
             patch.object(watch, "snapshot_files") as snapshot:
            self.assertIsNone(watch.prepare(item, "reconcile"))
            snapshot.assert_not_called()

    def test_discovery_pages_past_busy_closure_periods(self):
        noise = [self.issue(self.merged(number, merged_at=None)) for number in range(1000, 1100)]
        item = self.merged()
        self.assertEqual([17], self.reconcile(self.issues(noise, [self.issue(item)]), {17: item}))
        with patch.object(watch, "api", return_value=noise), self.assertRaises(watch.GitHubError):
            watch.merged_backlog(watch.ROLLOUT, set())

    def test_pre_rollout_history_stays_excluded_unless_seeded_or_tracked(self):
        item = self.merged(merged_at="2026-11-01T00:00:00Z")
        api = self.issues([self.issue(item)])
        self.assertEqual([], self.reconcile(api, {17: item}))
        self.assertEqual([17], self.reconcile(api, {17: item}, seeds={"17": {}}))
        self.assertEqual([17], self.reconcile(api, {17: item}, {17}, states={17: watch.facts(item) | {"complete": False}}))
        with patch.object(watch, "old_state", return_value={}), patch.object(watch, "seed_data", return_value={}):
            self.assertIsNone(watch.prepare(item, "reconcile"))

    def test_discovery_keeps_unmerged_and_owned_correction_exclusions(self):
        unmerged = self.merged(merged_at=None)
        owned = self.merged(number=117, user={"login": "github-actions[bot]"})
        owned["head"] |= {"ref": f"{watch.FIX_PREFIX}pr-17-window", "repo": {"id": 82, "full_name": watch.REPO}}
        items = {17: unmerged, 117: owned}
        self.assertEqual([], self.reconcile(self.issues([self.issue(unmerged), self.issue(owned)]), items))
        with patch.object(watch, "old_state", return_value={}), patch.object(watch, "seed_data", return_value={}):
            self.assertIsNone(watch.prepare(unmerged, "reconcile"))
            self.assertIsNone(watch.prepare(owned, "reconcile"))

    def test_watermark_keeps_tied_oldest_pending_merges_in_the_next_scan(self):
        class Frozen(watch.datetime):
            @classmethod
            def now(cls, tz=None):
                return watch.datetime(2026, 12, 10, tzinfo=tz)

        pending = {number: self.merged(number=number, merged_at="2026-12-05T06:00:00Z") for number in (18, 19)}
        published = self.merged(merged_at="2026-12-05T03:00:00Z")
        listed = [self.issue(item) for item in (*pending.values(), published)]

        listed[0]["updated_at"] = "2026-12-06T06:00:00Z"
        listed[1]["updated_at"] = listed[0]["updated_at"]

        def api(path, **_):
            if not path.startswith("issues?"):
                return []
            query = dict(parse_qsl(path.split("?", 1)[1]))
            return [issue for issue in listed if issue["updated_at"] > query["since"]] if query["page"] == "1" else []

        stored = {}
        with patch.object(watch, "discovery_since", side_effect=self.discovery_since), \
             patch.object(watch, "datetime", Frozen), patch.object(watch, "ref", return_value=self.base), \
             patch.object(watch, "file_at", side_effect=lambda *_, **__: stored.get("since")):
            with patch.object(watch, "api", side_effect=api), patch.object(watch, "checkpoint_numbers", return_value=set()), \
                 patch.object(watch, "graph_commit") as commit:
                watch.save_state(17, {"state": "merged", "complete": True})
            files = commit.call_args.args[3]
            self.assertEqual({"pr/17.json", watch.DISCOVERY}, set(files))
            stored["since"] = files[watch.DISCOVERY]
            self.assertEqual([18, 19], self.reconcile(api, pending | {17: published}, {17}))
            self.assertEqual("2026-12-05T06:00:00Z", json.loads(files[watch.DISCOVERY])["since"])
        with patch.object(watch, "file_at", return_value=json.dumps({"since": "2026-01-01T00:00:00Z"})):
            self.assertEqual(watch.ROLLOUT, self.discovery_since(self.base))

if __name__ == "__main__":
    unittest.main()
