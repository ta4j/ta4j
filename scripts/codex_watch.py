#!/usr/bin/env python3
"""Route ta4j correctness events and apply scoped, idempotent GitHub actions."""

import argparse
import base64
from datetime import datetime, timedelta, timezone
import hashlib
from html import escape
import io
import json
import os
from pathlib import Path
import re
import subprocess
from typing import NamedTuple
from urllib.parse import quote, urlencode
import zipfile

REPO = "ta4j/ta4j"
RELAY = ".github/workflows/codex-watch-events.yml"
STATE = "automation/codex-watch-state"
FIX_PREFIX = "automation/codex-watch-fixes/"
DISCOVERY = "discovery.json"
ROLLOUT = "2026-12-02T00:57:53Z"
DISCOVERY_PAGES = 20
DISCOVERY_LAG = timedelta(days=1)
SHA = re.compile(r"[0-9a-f]{40}\Z")
ROOT = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+){0,9}\Z")
JAVA = re.compile(r"ta4j-(?:core|examples)/src/(?:main|test)/java/(?:[A-Za-z0-9_]+/)*[A-Za-z0-9_]+\.java\Z")
EVENTS = {"opened", "synchronize", "reopened", "ready_for_review", "edited", "closed"}
SLICE = 8
PATCH_LIMIT = 12000
COMPARE_LIMIT = 300
MAINTAINER_ASSOCIATIONS = {"OWNER", "MEMBER"}
FIX_FORWARD = re.compile(
    r"^(?:@codex-watch fix-forward|(?:i approve|i agree to|approved|agreed|"
    r"(?:please )?proceed with|use|we agree to)(?:: +| +)(?:(?:a|the) +)?fix[- ]forward)[.!]?$",
    re.IGNORECASE | re.MULTILINE,
)
COMMIT = """
mutation($input:CreateCommitOnBranchInput!) {
  createCommitOnBranch(input:$input) { commit { oid signature { isValid } } }
}
"""


class GitHubError(RuntimeError):
    pass


class SignatureError(GitHubError):
    pass


class ReconciliationQueue(NamedTuple):
    eligible: int
    missed_merges: int
    oldest_merge: tuple[int, str] | None
    selected: list[tuple[int, str]]


def gh(path, payload=None, pages=False, method=None, missing=False):
    cmd = ["gh", "api", path]
    if pages:
        cmd += ["--paginate", "--slurp"]
    if method:
        cmd += ["--method", method]
    data = None
    if payload is not None:
        cmd += ["--method", method or "POST", "--input", "-"] if not method else ["--input", "-"]
        data = json.dumps(payload)
    process = subprocess.run(cmd, input=data, capture_output=True, text=True, check=False)
    if process.returncode:
        if missing and re.search(r"\(HTTP 404\)", process.stderr):
            return None
        raise GitHubError(f"GitHub request failed ({process.stderr.strip()[:350]})")
    return json.loads(process.stdout) if process.stdout.strip() else None


def api(path, **kwargs):
    return gh(f"repos/{REPO}/{path}", **kwargs)


def rows(path):
    return [item for page in api(path, pages=True) for item in page]


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=True, sort_keys=True).encode()).hexdigest()


def ref(branch):
    result = api(f"git/ref/heads/{quote(branch, safe='/')}", missing=True)
    return result["object"]["sha"] if result else None


def file_at(path, revision, missing=False):
    result = api(f"contents/{quote(path, safe='/')}?ref={quote(revision, safe='')}", missing=missing)
    if result is None:
        return None
    return base64.b64decode(result["content"]).decode()


def pr(number):
    if type(number) is not int or number < 1:
        raise ValueError("Invalid PR number")
    item = api(f"pulls/{number}")
    if item["base"]["repo"]["full_name"] != REPO:
        raise ValueError("Unexpected base repository")
    return item


def correction_source(item):
    head = item["head"]
    head_repo = head.get("repo") or {}
    base_repo = item["base"]["repo"]
    if (head_repo.get("full_name") != REPO or head_repo.get("id") != base_repo.get("id")
            or (item.get("user") or {}).get("login") != "github-actions[bot]"):
        return None
    match = re.fullmatch(re.escape(FIX_PREFIX) + r"pr-([1-9][0-9]*)-([a-z0-9]+(?:-[a-z0-9]+){0,9})", head["ref"])
    return int(match[1]) if match and len(match[2]) <= 68 else None


def relay_destination(item, action):
    source = correction_source(item)
    if source is None:
        return item["number"], action
    if action == "closed" and item["state"] == "closed":
        return source, "remediation"
    return None


def facts(item):
    return {
        "number": item["number"], "head": item["head"]["sha"],
        "base": item["base"]["sha"], "base_ref": item["base"]["ref"],
        "state": "merged" if item.get("merged") or item.get("merged_at") else item["state"],
        "draft": item["draft"], "head_repo": (item["head"].get("repo") or {}).get("id"),
        "head_ref": item["head"]["ref"], "correction_source": correction_source(item),
    }


def from_relay(run, signal, item):
    """Use a relay artifact only as a hint tied to GitHub's own run and PR."""
    current = facts(item)
    source_repo = (run.get("head_repository") or {}).get("id")
    return (run["event"] == "pull_request" and run["conclusion"] == "success"
            and run["path"].split("@", 1)[0] == RELAY
            and signal["action"] in EVENTS and current["number"] == signal["pr"]
            and SHA.fullmatch(signal["head"]) is not None
            and signal["head"] == run["head_sha"] == current["head"]
            and current["head_repo"] == source_repo
            and current["head_ref"] == run["head_branch"])


def relay_signal(run):
    if (run["event"] != "pull_request" or run["conclusion"] != "success"
            or run["path"].split("@", 1)[0] != RELAY):
        return None
    artifacts = api(f"actions/runs/{int(run['id'])}/artifacts?name=codex-pr-signal")["artifacts"]
    if len(artifacts) != 1 or artifacts[0]["expired"] or artifacts[0]["size_in_bytes"] > 4096:
        return None
    data = subprocess.check_output(["gh", "api", f"repos/{REPO}/actions/artifacts/{int(artifacts[0]['id'])}/zip"], timeout=20)
    if len(data) > 4096:
        return None
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            entries = archive.infolist()
            if len(entries) != 1 or entries[0].filename != "signal.json" or entries[0].file_size > 1024:
                return None
            signal = json.loads(archive.read(entries[0]))
    except (ValueError, zipfile.BadZipFile, RuntimeError):
        return None
    if (not isinstance(signal, dict) or set(signal) != {"pr", "head", "action"}
            or type(signal["pr"]) is not int or signal["pr"] < 1
            or not isinstance(signal["head"], str) or not SHA.fullmatch(signal["head"])
            or not isinstance(signal["action"], str) or signal["action"] not in EVENTS
            or signal["head"] != run["head_sha"]):
        return None
    return signal


def state_path(number, canary=False):
    return f"canary/{number}.json" if canary else f"pr/{number}.json"


def old_state(number, canary=False):
    state = ref(STATE)
    data = file_at(state_path(number, canary), state, missing=True) if state else None
    return json.loads(data) if data else {}


def graph_commit(branch, expected, title, files):
    additions = [{"path": path, "contents": base64.b64encode(contents.encode()).decode()}
                 for path, contents in files.items()]
    data = gh("graphql", payload={"query": COMMIT, "variables": {"input": {
        "branch": {"repositoryNameWithOwner": REPO, "branchName": branch},
        "expectedHeadOid": expected, "message": {"headline": title},
        "fileChanges": {"additions": additions},
    }}})
    commit = data["data"]["createCommitOnBranch"]["commit"]
    if not (commit["signature"] or {}).get("isValid"):
        raise SignatureError("GitHub did not verify the signature")
    return commit["oid"]


def create_ref(branch, start):
    try:
        api("git/refs", payload={"ref": f"refs/heads/{branch}", "sha": start})
    except GitHubError:
        if not ref(branch):
            raise


def save_state(number, record, canary=False):
    path = state_path(number, canary)
    since = discovery_watermark(number) if record.get("state") == "merged" and not canary else None
    if not ref(STATE):
        create_ref(STATE, ref("master"))
    for attempt in range(5):
        cursor = ref(STATE)
        files = {path: json.dumps(record, separators=(",", ":"), sort_keys=True) + "\n"}
        if since and since > discovery_since(cursor):
            files[DISCOVERY] = json.dumps({"since": since}) + "\n"
        try:
            graph_commit(STATE, cursor, f"Checkpoint ta4j PR #{number}", files)
            return
        except SignatureError:
            raise
        except GitHubError:
            if ref(STATE) == cursor or attempt == 4:
                raise


def snapshot_files(snapshot):
    base, head = snapshot["base"], snapshot["head"]
    if not SHA.fullmatch(base) or not SHA.fullmatch(head):
        raise ValueError("The review snapshot must identify exact commits")
    return api(f"compare/{base}...{head}")["files"]


def fingerprints(changes):
    return {f["filename"]: digest([f["sha"], f["status"], f.get("previous_filename"), f.get("patch")])
            for f in changes}


def repository_path(path):
    return (re.fullmatch(r"[A-Za-z0-9._/ -]{1,300}", path) is not None
            and all(part not in {"", ".", ".."} for part in path.split("/")))


def dependency_fingerprint(path, revision):
    result = api(f"contents/{quote(path, safe='/')}?ref={quote(revision, safe='')}", missing=True)
    if isinstance(result, list):
        return digest(sorted((entry["name"], entry["sha"]) for entry in result))
    return result["sha"] if result else None


def base_dependencies(prior, base):
    if prior.get("base") == base:
        return prior.get("dependencies", {})
    return {path: dependency_fingerprint(path, base) for path in prior.get("dependencies", {})}


def pending_files(manifest, prior, deps, base_ref):
    if (prior.get("base_ref") != base_ref
            or deps != prior.get("dependencies", {})):
        return list(manifest)
    covered = prior.get("covered", {})
    return [path for path, version in manifest.items() if covered.get(path) != version]


def seed_data():
    return json.loads(Path(".github/codex-watch-baseline.json").read_text())


def checkpoint_numbers():
    branch = ref(STATE)
    if not branch:
        return set()
    tree_oid = api(f"git/commits/{branch}")["tree"]["sha"]
    root = api(f"git/trees/{tree_oid}")["tree"]
    folder = next((entry for entry in root if entry["path"] == "pr" and entry["type"] == "tree"), None)
    if not folder:
        return set()
    checkpoints = api(f"git/trees/{folder['sha']}")
    if checkpoints.get("truncated"):
        raise GitHubError("Checkpoint tree was truncated")
    return {int(entry["path"].removesuffix(".json")) for entry in checkpoints["tree"]
            if entry["type"] == "blob" and re.fullmatch(r"[1-9][0-9]*\.json", entry["path"])}


def discovery_since(branch=None):
    branch = branch or ref(STATE)
    data = file_at(DISCOVERY, branch, missing=True) if branch else None
    return max(json.loads(data)["since"], ROLLOUT) if data else ROLLOUT


def discoverable(item):
    return bool(item.get("merged_at")) and item["merged_at"] >= ROLLOUT


def merged_backlog(since, checkpointed):
    """Eligible merges without checkpoints, with merge and last-update timestamps."""
    found = {}
    for page in range(1, DISCOVERY_PAGES + 1):
        batch = api("issues?" + urlencode({"state": "closed", "since": since, "sort": "updated",
                                           "direction": "desc", "per_page": 100, "page": page}))
        for issue in batch:
            merged = issue.get("pull_request") or {}
            if (discoverable(merged) and issue["number"] not in checkpointed
                    and ((issue.get("user") or {}).get("login") != "github-actions[bot]"
                         or correction_source(pr(issue["number"])) is None)):
                found[issue["number"]] = {"merged_at": merged["merged_at"], "updated_at": issue["updated_at"]}
        if len(batch) < 100:
            return found
    raise GitHubError("Merged pull request discovery exceeded its page budget")


def discovery_watermark(published):
    try:
        backlog = merged_backlog(discovery_since(), checkpoint_numbers() | {published})
    except GitHubError:
        return None
    oldest = datetime.now(timezone.utc)
    for entry in backlog.values():
        oldest = min(oldest, datetime.fromisoformat(entry["updated_at"]))
    return (oldest - DISCOVERY_LAG).strftime("%Y-%m-%dT%H:%M:%SZ")


def tracked_corrections(state):
    return any("fix" in routes and state.get("dispositions", {}).get(root) == "open"
               for root, routes in state.get("links", {}).items())


def reconciliation_queue():
    seeds = seed_data()
    recent = api("pulls?state=closed&sort=updated&direction=desc&per_page=25")
    open_prs = rows("pulls?state=open&per_page=100")
    items = {item["number"]: facts(item) for item in recent + open_prs}
    seed_numbers = set(map(int, seeds))
    checkpointed = checkpoint_numbers()
    backlog = merged_backlog(discovery_since(), checkpointed)
    extra_states = {}
    for number in (seed_numbers | checkpointed | backlog.keys()) - items.keys():
        state = old_state(number)
        if number not in seed_numbers and state.get("terminal") and not state.get("retry") and not state.get("closure_recheck") and not tracked_corrections(state):
            continue
        extra_states[number] = state
        items[number] = facts(pr(number))
    selected = []
    missed = []
    for number, item in items.items():
        if item["correction_source"] is not None:
            continue
        state = extra_states[number] if number in extra_states else old_state(number)
        if item["state"] != "open" and number not in seed_numbers and number not in backlog and not state:
            continue
        links = state.get("links", {})
        linked_change = tracked_corrections(state) and correction_dispositions(links) != state.get("dispositions", {})
        if linked_change:
            selected.append((state.get("run", 0), number, "linked corrective PR changed"))
            continue
        pending_roots = bool(state.get("closure_recheck") or (item["state"] == "merged" and state.get("pending_roots")))
        if item["state"] == "open" and state.get("pending_roots"):
            pending_roots = pending_roots or any(fix_forward_authority(number, item["head"]))
        if ((state.get("blocked") or state.get("capped")) and not pending_roots and state.get("remaining") is False and not state.get("retry")
                and all(state.get(key) == item[key] for key in ("head", "base", "base_ref", "state", "draft"))):
            continue
        if (state.get("terminal") and not state.get("retry") and not pending_roots and item["state"] != "open"
                and state.get("head") == item["head"] and state.get("state") == item["state"]):
            continue
        if number in backlog and not state:
            missed.append(number)
            reason = "missed merge without a checkpoint"
        elif state.get("retry"):
            reason = "previous action needs a retry"
        elif pending_roots:
            reason = "pending finding needs follow-up"
        elif not state:
            reason = "unfinished baseline" if number in seed_numbers else "unreviewed open PR"
        elif any(state.get(key) != item[key] for key in ("head", "base", "base_ref", "state", "draft")):
            reason = "PR snapshot changed"
        elif not state.get("complete"):
            reason = "review coverage is incomplete"
        else:
            continue
        selected.append((state.get("run", 0), number, reason))

    oldest = min(missed, key=lambda number: (backlog[number]["merged_at"], number), default=None)
    ordered = sorted(selected, key=lambda entry: (entry[1] != oldest, entry[0], entry[1]))
    return ReconciliationQueue(
        len(selected), len(missed),
        (oldest, backlog[oldest]["merged_at"]) if oldest is not None else None,
        [(number, "oldest missed merge (reserved slot)" if number == oldest else reason)
         for _, number, reason in ordered[:3]],
    )


def reconcile_candidates():
    return [number for number, _ in reconciliation_queue().selected]


def prepare(item, direction, canary=False):
    current = facts(item)
    number = current["number"]
    if current["correction_source"] is not None:
        return None
    prior = old_state(number, canary)
    same_snapshot = all(prior.get(key) == current[key]
                        for key in ("head", "base", "base_ref", "state", "draft"))
    check_links = direction == "reconcile" and same_snapshot and tracked_corrections(prior)
    if direction == "remediation" or check_links:
        dispositions = correction_dispositions(prior.get("links", {}))
        if prior and prior.get("dispositions", {}) != dispositions:
            return {"pr": current, "prior": prior, "probe": False, "dispositions": dispositions}
        if direction == "remediation":
            return None
    if direction == "edited" and prior.get("head") == current["head"] and prior.get("base_ref") == current["base_ref"]:
        return None
    closure_recheck = sorted(prior.get("closure_recheck", []))
    new_authority = None
    if direction == "reconcile" and current["state"] == "open" and (prior.get("pending_roots") or prior.get("retry")):
        new_authority = fix_forward_authority(number, current["head"])
    pending_roots = bool(prior.get("retry") or closure_recheck or (current["state"] == "merged" and prior.get("pending_roots"))
                         or (new_authority and any(new_authority)))
    if same_snapshot and ((prior.get("complete") and not prior.get("retry") and not pending_roots)
                          or direction != "reconcile"):
        return None
    status = current["state"]
    seed = seed_data().get(str(number), {})
    unresolved = bool(prior.get("links") or prior.get("retry") or seed.get("links"))
    if status != "open" and prior.get("terminal") and same_snapshot and not prior.get("retry") and not pending_roots:
        return None
    inputs_changed = any(prior.get(key) != current[key] for key in ("head", "base", "base_ref"))
    keep_coverage = status == "merged" and (
        bool(seed) or (bool(prior) and (not prior.get("complete") or inputs_changed))
        or (direction in {"closed", "reconcile"} and not prior and (direction == "closed" or discoverable(item)))
    )
    if status != "open" and not unresolved and not keep_coverage:
        if not prior and not seed:
            return None
        return {"pr": current, "prior": prior, "probe": False, "seal_terminal": True}
    if status == "closed":
        changes = []
    else:
        compare_snapshot = current
        merge_commit = item.get("merge_commit_sha")
        if status == "merged" and merge_commit and SHA.fullmatch(merge_commit):
            parents = api(f"commits/{merge_commit}")["parents"]
            if parents:
                compare_snapshot = current | {"base": parents[0]["sha"]}
        changes = snapshot_files(compare_snapshot)
    manifest = fingerprints(changes)
    dependencies = base_dependencies(prior, current["base"])
    coverage = prior
    if prior.get("base") != current["base"]:
        unknown = set(prior.get("dependency_unknown", []))
        stable = {path: version for path, version in prior.get("covered", {}).items()
                  if prior.get("dependencies") and path not in unknown}
        coverage = prior | {"covered": stable}
    todo = pending_files(manifest, coverage, dependencies, current["base_ref"])
    blocked = {f["filename"]: manifest[f["filename"]] for f in changes
               if not f.get("patch") or len(f["patch"]) > PATCH_LIMIT}
    pending = [path for path in todo if path not in blocked]
    attempted = prior.get("attempted", {})
    pending.sort(key=lambda path: attempted.get(path) == manifest[path])
    selected = set(pending[:SLICE])
    covered = {path: manifest[path] for path in manifest if path not in todo}
    capped = (status != "closed" and
              (len(changes) < item.get("changed_files", 0)
               or (len(changes) == COMPARE_LIMIT and "changed_files" not in item)))
    record = {"pr": current, "prior": prior, "manifest": manifest, "covered": covered,
              "dependencies": dependencies, "blocked": blocked, "capped": capped,
              "remaining": bool(pending), "complete": not todo and not capped}
    if not pending and not pending_roots:
        if status == "open" and (not prior or prior.get("draft") == current["draft"]):
            return record | {"probe": False}
        if status == "merged" and not unresolved:
            return record | {"probe": False}
    reviews = rows(f"pulls/{number}/reviews?per_page=100")
    comments = rows(f"pulls/{number}/comments?per_page=100")
    entries = [dict(metadata, patch_complete=True) for metadata in changes if metadata["filename"] in selected]
    related = related_evidence(number)
    maintainer = item["author_association"] in MAINTAINER_ASSOCIATIONS or item["user"]["login"] == "TheCookieLab"
    if new_authority is not None:
        approved, agreement = new_authority
    elif status == "open" and not maintainer:
        approved, agreement = fix_forward_authority(number, current["head"], reviews)
    else:
        approved, agreement = effective_approval(reviews, current["head"]), None
    return record | {
        "probe": bool(entries or pending_roots or status != "open" or prior.get("draft") != current["draft"]),
        "recheck_root": closure_recheck[0] if closure_recheck else None,
        "master": ref("master"), "maintainer": maintainer, "approved": approved, "fix_forward": agreement,
        "changes": entries, "seed": seed, "related": related,
        "reviews": [{k: x.get(k) for k in ("html_url", "state", "commit_id", "body")}
                    | {"body": (x.get("body") or "")[:1800]} for x in reviews[-12:]],
        "comments": [{k: x.get(k) for k in ("html_url", "path", "line")}
                     | {"body": (x.get("body") or "")[:1500]} for x in comments[-12:]],
    }


def effective_approval(reviews, head):
    decisions = {}
    for review in reviews:
        user = (review.get("user") or {}).get("login")
        if review["author_association"] in MAINTAINER_ASSOCIATIONS or user == "TheCookieLab":
            if review["state"] in {"APPROVED", "CHANGES_REQUESTED", "DISMISSED"}:
                decisions[user] = (review["state"], review["commit_id"])
    return ("APPROVED", head) in decisions.values()


def fix_forward_agreement(comments):
    for comment in reversed(comments):
        if (comment["author_association"] not in MAINTAINER_ASSOCIATIONS
                and comment["user"]["login"] != "TheCookieLab"):
            continue
        inside_code = False
        lines = []
        for line in (comment.get("body") or "").splitlines():
            line = line.strip()
            if line.startswith(("```", "~~~")):
                inside_code = not inside_code
            elif not inside_code and not line.startswith(">") and re.search(r"\bfix[- ]forward\b", line, flags=re.I):
                lines.append(line)
        if lines:
            return comment["html_url"] if FIX_FORWARD.fullmatch(lines[-1]) else None
    return None


def fix_forward_authority(number, head, reviews=None):
    if reviews is None:
        reviews = rows(f"pulls/{number}/reviews?per_page=100")
    approved = effective_approval(reviews, head)
    agreement = None if approved else fix_forward_agreement(rows(f"issues/{number}/comments?per_page=100"))
    return approved, agreement


def related_evidence(number):
    query = """
    query($number:Int!) {
      repository(owner:"ta4j",name:"ta4j") { pullRequest(number:$number) {
        reviewThreads(first:24) { nodes { isResolved comments(first:1) {
          nodes { path url }
        } } }
        timelineItems(last:20,itemTypes:[CROSS_REFERENCED_EVENT]) { nodes {
          ... on CrossReferencedEvent { source { ... on PullRequest {
            number url title state headRefOid headRefName repository { nameWithOwner }
          } } }
        } }
      } }
    }
    """
    result = gh("graphql", payload={"query": query, "variables": {"number": number}})
    entry = result["data"]["repository"]["pullRequest"]
    return {"threads": entry["reviewThreads"]["nodes"],
            "linked_prs": [node["source"] for node in entry["timelineItems"]["nodes"]
                           if (node.get("source") or {}).get("repository", {}).get("nameWithOwner") == REPO]}


def review_body(result):
    finding = result["finding"]
    return "\n\n".join([f"[{finding['severity']}] {finding['problem']}", f"Trigger: {finding['trigger']}",
                       f"Expected: {finding['expected']}", f"Actual: {finding['actual']}",
                       f"Impact: {finding['impact']}", f"Correction: {finding['correction']}",
                       f"JUnit regression: {finding['regression']}"])


def changed_right_line(patch, line):
    if type(line) is not int or line < 1:
        return False
    right = None
    for row in patch.splitlines():
        if row.startswith("@@"):
            match = re.search(r" \+(\d+)(?:,\d+)? @@", row)
            right = int(match[1]) if match else None
        elif right is not None and row.startswith(("+", " ")):
            if row.startswith("+") and right == line:
                return True
            right += 1
    return False


def review(number, head, result, changes):
    marker = f"<!-- ta4j-codex-watch:{result['root']} -->"
    for old in rows(f"pulls/{number}/reviews?per_page=100"):
        if old["user"]["login"] == "github-actions[bot]" and marker in (old.get("body") or ""):
            return old["html_url"]
    body = review_body(result)
    details = {"commit_id": head, "event": "COMMENT", "body": f"{body}\n\n{marker}"}
    finding = result["finding"]
    for change in changes:
        if change["filename"] == finding["path"] and changed_right_line(change["patch"], finding["line"]):
            details["body"] = marker
            details["comments"] = [{"path": finding["path"], "line": finding["line"],
                                    "side": "RIGHT", "body": body}]
            break
    return api(f"pulls/{number}/reviews", payload=details)["html_url"]


def linked_review(number, record, result):
    target = result.get("target_pr", 0)
    if type(target) is not int or target < 1 or target == number:
        return None
    prefix = f"{FIX_PREFIX}pr-{number}-"
    expected = next((item for item in record.get("related", {}).get("linked_prs", [])
                     if item["number"] == target and item["state"] == "OPEN"
                     and item.get("headRefName", "").startswith(prefix)), None)
    if not expected:
        return None
    live = next((item for item in related_evidence(number)["linked_prs"]
                 if item["number"] == target and item["state"] == "OPEN"), None)
    if not live or any(live[key] != expected[key] for key in ("headRefOid", "headRefName")):
        return None
    target_pr = pr(target)
    snapshot = facts(target_pr)
    if (snapshot["state"] != "open" or snapshot["head"] != live["headRefOid"]
            or snapshot["head_ref"] != live["headRefName"]
            or snapshot["correction_source"] != number):
        return None
    changes = snapshot_files(snapshot)
    for change in changes:
        change["patch"] = change.get("patch") or ""
    return review(target, live["headRefOid"], result, changes)


def verified_correction(head, base, files):
    commit = api(f"commits/{head}")
    return (commit["commit"]["verification"]["verified"]
            and [parent["sha"] for parent in commit["parents"]] == [base]
            and {change["filename"] for change in commit["files"]} == set(files)
            and all(file_at(path, head, missing=True) == contents for path, contents in files.items()))


def correction(record, result):
    number = record["pr"]["number"]
    base = record["master"]
    root = result["root"]
    branch = f"{FIX_PREFIX}pr-{number}-{root}"
    open_prs = api("pulls?" + urlencode({"state": "open", "head": f"ta4j:{branch}"}))
    if open_prs:
        return open_prs[0]["html_url"]
    brief = result["finding"]["problem"].splitlines()[0][:65]
    if ref("master") != base:
        return None
    files = {}
    if not 1 <= len(result["edits"]) <= 5:
        return None
    for edit in result["edits"]:
        path, before, after = edit["path"], edit["before"], edit["after"]
        if not JAVA.fullmatch(path) or path in files or not before or before == after or max(len(before), len(after)) > 12000:
            return None
        original = file_at(path, base, missing=True)
        if original is None or original.count(before) != 1:
            return None
        files[path] = original.replace(before, after, 1)
    if not any("/src/test/" in path for path in files) or not any("/src/main/" in path for path in files):
        return None
    remote = ref(branch)
    if remote is None:
        create_ref(branch, base)
        remote = ref(branch)
    if remote == base:
        graph_commit(branch, base, f"Fix ta4j correctness: {brief}", files)
    elif not verified_correction(remote, base, files):
        return None
    return api("pulls", payload={"base": "master", "head": branch, "draft": True,
               "title": f"Fix ta4j correctness: {brief}",
               "body": f"Source: https://github.com/{REPO}/pull/{number}\n\n{review_body(result)}"
                       "\n\nValidation: source and patch checked. JUnit and the repository gate still need to run."})["html_url"]



def correction_dispositions(links):
    dispositions = {}
    for root, routes in links.items():
        match = re.fullmatch(r"https://github\.com/ta4j/ta4j/pull/(\d+)", routes.get("fix", ""))
        if match:
            dispositions[root] = facts(pr(int(match[1])))["state"]
    return dispositions

def closed_corrections(prior, dispositions):
    accepted = set(prior.get("reconciled_roots", []))
    return {root for root, status in dispositions.items()
            if status == "closed" and prior.get("dispositions", {}).get(root) == "open"
            and root not in accepted}


def write_summary(message):
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(message, file=summary)


def write_reconciliation_preview(queue):
    lines = ["## Reconciliation preview", "",
             f"Eligible PRs: {queue.eligible}",
             f"Eligible merged PRs without checkpoints: {queue.missed_merges}"]
    if queue.oldest_merge is None:
        lines.append("Oldest waiting merge: none")
    else:
        number, merged_at = queue.oldest_merge
        lines.append(f"Oldest waiting merge: #{number} ({merged_at})")
    lines.extend(["", "PRs selected for the next pass:"])
    lines.extend(f"- [#{number}](https://github.com/{REPO}/pull/{number}): {reason}"
                 for number, reason in queue.selected)
    if not queue.selected:
        lines.append("- None")
    write_summary("\n".join(lines))


def publish(record, result, canary=False):
    current = record["pr"]
    number = current["number"]
    prior = record["prior"]
    if facts(pr(number)) != current or old_state(number, canary) != prior:
        return
    if record.get("seal_terminal"):
        save_state(number, prior | current | {"terminal": True, "run": int(os.environ["GITHUB_RUN_ID"])}, canary)
        return
    if "dispositions" in record:
        recheck = set(prior.get("closure_recheck", [])) | closed_corrections(prior, record["dispositions"])
        save_state(number, prior | {"dispositions": record["dispositions"],
                                    "closure_recheck": sorted(recheck),
                                    "terminal": prior.get("terminal", False) and not recheck}, canary)
        return
    covered = dict(record["covered"])
    trustworthy = {entry["filename"] for entry in record.get("changes", []) if entry["patch_complete"]}
    if result:
        for path in set(result["covered"]) & trustworthy:
            covered[path] = record["manifest"][path]
    unknown = set(prior.get("dependency_unknown", []))
    dependencies = dict(record["dependencies"])
    if result:
        requested = set(result["dependencies"])
        reported = {path for path in result["dependencies"][:16] if repository_path(path)}
        reviewed = set(result["covered"]) & trustworthy
        if reported and reported == requested:
            unknown.difference_update(reviewed)
        else:
            unknown.update(reviewed)
        for path in sorted(reported - dependencies.keys()):
            dependencies[path] = dependency_fingerprint(path, current["base"])
    links = {root: dict(routes) for root, routes in prior.get("links", {}).items()}
    dispositions = correction_dispositions(links) if result else prior.get("dispositions", {})
    reconciled = set(prior.get("reconciled_roots", []))
    recheck = set(prior.get("closure_recheck", [])) | closed_corrections(prior, dispositions)
    recheck_root = record.get("recheck_root")
    if result and not canary:
        reconciled.update(set(result.get("reconciled_roots", [])) & links.keys())
    retry = bool(prior.get("retry"))
    retry_root = prior.get("retry_root")
    if retry_root in reconciled:
        retry, retry_root = False, None
    notify = None
    if result and not canary and result["route"] != "none":
        route = result["route"]
        root = result["root"]
        if not ROOT.fullmatch(root) or len(root) > 68:
            raise ValueError("Invalid finding identifier")
        if route == "fallback":
            if not result["fallback"].strip():
                raise ValueError("A remediation handoff needs a self-contained assignment")
        else:
            finding = result["finding"]
            if (finding["severity"] not in {"P0", "P1", "P2"}
                    or not all(finding[key].strip() for key in ("problem", "trigger", "expected", "actual",
                                                                "impact", "correction", "regression"))):
                raise ValueError("Actionable output needs a concrete, complete correctness finding")
        target = result.get("target_pr") or number
        rechecking = root == recheck_root and root in recheck
        retrying = retry and root == retry_root
        if retrying:
            retry, retry_root = False, None
        receipt_key = f"review:{target}" if route == "review" else route
        if rechecking or retrying or receipt_key not in links.get(root, {}):
            link = None
            blocker = result["fallback"]
            if rechecking and route == "fix":
                blocker = ("The prior corrective PR closed without merging. Check the maintainer disposition and "
                           "route the still-valid defect to an authorized replacement. " + blocker).strip()
            agreed = record.get("fix_forward")
            approved = route != "fallback" and record.get("approved") and effective_approval(
                rows(f"pulls/{number}/reviews?per_page=100"), current["head"]
            )
            if route != "fallback" and agreed:
                comments = rows(f"issues/{number}/comments?per_page=100")
                agreed = fix_forward_agreement(comments) == agreed
            try:
                if route == "review" and result.get("target_pr"):
                    link = linked_review(number, record, result)
                elif route == "review" and current["state"] == "open" and not record["maintainer"] and not approved and not agreed:
                    link = review(number, current["head"], result, record["changes"])
                if route == "fix" and not rechecking and (current["state"] == "merged" or record["maintainer"] or approved or agreed):
                    link = correction(record, result)
            except GitHubError as error:
                if not isinstance(error, SignatureError):
                    retry, retry_root = True, root
                blocker = f"{error}\n\n{blocker}".strip()
            if link:
                links.setdefault(root, {})[receipt_key] = link
                if result["route"] == "fix":
                    dispositions[root] = "open"
                notify = f"{link}\n\n{result['finding']['problem']}\n\nValidation: static source review."
            elif ("closure_fallback" if rechecking else "fallback") not in links.get(root, {}):
                fallback_key = "closure_fallback" if rechecking else "fallback"
                run_url = f"https://github.com/{REPO}/actions/runs/{int(os.environ['GITHUB_RUN_ID'])}"
                links.setdefault(root, {})[fallback_key] = run_url
                evidence = "" if route == "fallback" else review_body(result) + "\n\n"
                detail = blocker or "The workflow could not publish the scoped action. Verify the current head and deliver the correction with the required regression tests."
                prompt = f"Repository: {REPO}\nPR: https://github.com/{REPO}/pull/{number}\nExact head: {current['head']}\n\n{evidence}{detail}"
                notify = f"<pre>{escape(prompt)}</pre>"
    if result and not canary and recheck_root in recheck and not retry:
        routed = result.get("root") == recheck_root and result["route"] != "none"
        if routed or recheck_root in reconciled:
            recheck.discard(recheck_root)
        elif result["route"] == "none":
            recheck.discard(recheck_root)
            run_url = f"https://github.com/{REPO}/actions/runs/{int(os.environ['GITHUB_RUN_ID'])}"
            links.setdefault(recheck_root, {})["closure_fallback"] = run_url
            previous = links[recheck_root].get("fix", "")
            assignment = (f"Revalidate {recheck_root} at https://github.com/{REPO}/pull/{number} "
                          f"and exact head {current['head']}. The prior correction closed unmerged: {previous}. "
                          "Check the maintainer disposition and confirm the defect on master. If it still applies, "
                          "route the minimal signed correction with focused regression evidence under the existing policy.")
            notify = f"<pre>{escape(assignment)}</pre>"
    if retry:
        covered = record["covered"]
    closed = current["state"] == "closed"
    complete = (prior.get("complete", False) if closed
                else not retry and not record.get("capped") and len(covered) == len(record["manifest"]))
    attempted = {entry["filename"] for entry in record.get("changes", [])}
    pending_roots = sorted(root for root, routes in links.items()
                           if f"review:{number}" in routes and not ({"fix", "fallback"} & routes.keys())
                           and root not in reconciled)
    store = current | {
        "covered": prior.get("covered", {}) if closed else covered, "dependencies": dependencies,
        "dependency_unknown": sorted(unknown if closed else unknown & covered.keys()),
        "links": links, "pending_roots": pending_roots, "reconciled_roots": sorted(reconciled),
        "closure_recheck": sorted(recheck),
        "attempted": (prior.get("attempted", {}) if closed else
                      {path: version for path, version in record["manifest"].items()
                       if prior.get("attempted", {}).get(path) == version or path in attempted}),
        "blocked": record.get("blocked", {}), "capped": record.get("capped", False),
        "dispositions": dispositions, "retry": retry, "retry_root": retry_root, "complete": complete,
        "remaining": bool(set(record["manifest"]) - set(covered) - set(record.get("blocked", {}))),
        "terminal": not retry and not recheck and (closed or (current["state"] == "merged" and complete and not pending_roots)),
        "run": int(os.environ["GITHUB_RUN_ID"]),
    }
    save_state(number, store, canary)
    if notify:
        write_summary(notify)


def emit(name, value):
    encoded = value if isinstance(value, str) else json.dumps(value, separators=(",", ":"))
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print(f"{name}={encoded}", file=output)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=("select", "reconcile-preview", "prepare", "publish"))
    parser.add_argument("--directory", type=Path, default=Path("."))
    parser.add_argument("--pr", type=int)
    parser.add_argument("--direction", default="")
    parser.add_argument("--only-pr", type=int)
    parser.add_argument("--canary", action="store_true")
    opts = parser.parse_args()
    path = opts.directory / "input.json"
    if opts.command == "select":
        numbers = []
        direction = opts.direction
        if opts.pr:
            numbers = [opts.pr]
        elif direction == "relay":
            event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
            run = event["workflow_run"]
            signal = relay_signal(run)
            if signal:
                item = pr(signal["pr"])
                if from_relay(run, signal, item):
                    destination = relay_destination(item, signal["action"])
                    if destination:
                        number, direction = destination
                        numbers = [number]
        elif direction == "reconcile":
            numbers = reconcile_candidates()
        if opts.only_pr is not None:
            numbers = [number for number in numbers if number == opts.only_pr]
        emit("numbers", numbers)
        emit("direction", direction or "reconcile")
    elif opts.command == "reconcile-preview":
        write_reconciliation_preview(reconciliation_queue())
        emit("numbers", [])
    elif opts.command == "prepare":
        record = prepare(pr(opts.pr), opts.direction, opts.canary)
        emit("pending", record is not None)
        emit("probe", bool(record and record["probe"]))
        if record:
            opts.directory.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(record, ensure_ascii=True))
    elif opts.command == "publish":
        result = opts.directory / "result.json"
        record = json.loads(path.read_text())
        if record["pr"]["number"] != opts.pr or record["probe"] != result.is_file():
            raise ValueError("Publisher received a result for an unexpected pull request or run")
        publish(record, json.loads(result.read_text()) if result.is_file() else None, opts.canary)


if __name__ == "__main__":
    main()
