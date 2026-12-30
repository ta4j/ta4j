#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
python3 - "$root" <<'PY'
from pathlib import Path
import re
import sys
import unittest

root = Path(sys.argv.pop())
workflows = root / '.github/workflows'

class TriggerTests(unittest.TestCase):
    def test_no_workflow_uses_pull_request_target(self):
        # GitHub blocks pull_request_target on public repositories by default: runs fail at startup.
        for path in workflows.glob('*.yml'):
            self.assertNotRegex(path.read_text(), r'(?m)^\s*pull_request_target\s*:', str(path))

    def test_freeze_controller_wakes_on_verify_and_signal(self):
        text = (workflows / 'release-freeze.yml').read_text()
        self.assertRegex(text, r'(?m)^    workflows: \[Run Verify, Release Freeze Signal\]$')
        self.assertRegex(text, r'(?m)^  schedule:\n    - cron: "\*/30 \* \* \* \*"$')

    def test_signal_is_unprivileged_and_covers_pr_metadata_changes(self):
        text = (workflows / 'release-freeze-signal.yml').read_text()
        self.assertRegex(text, r'(?m)^name: Release Freeze Signal$')
        self.assertRegex(text, r'(?m)^permissions: \{\}$')
        self.assertNotIn('uses:', text)
        self.assertNotIn('secrets.', text)
        types = re.search(r'(?m)^    types: \[(.*)\]$', text).group(1).split(', ')
        self.assertEqual({'opened', 'reopened', 'edited', 'labeled', 'unlabeled', 'closed', 'ready_for_review'}, set(types))

unittest.main(verbosity=2)
PY
