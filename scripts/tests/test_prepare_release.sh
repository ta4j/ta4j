#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# test_prepare_release.sh
#
# Tests the responsibilities of prepare-release.sh:
#   - CHANGELOG transformation
#   - README version updates
#   - Release notes file creation
#   - Output variables
# =============================================================================

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/scripts/prepare-release.sh"

cleanup() {
  if [[ -n "${TMP:-}" && -d "$TMP" ]]; then
    rm -rf "$TMP"
  fi
  return 0
}
trap cleanup EXIT

fail() { echo "[FAIL] $1" >&2; exit 1; }
pass() { echo "[PASS] $1"; }

expect_contains() {
  local haystack="$1"
  local needle="$2"
  local msg="$3"
  if ! grep -Fq "$needle" <<<"$haystack"; then
    fail "$msg (missing: '$needle')"
  fi
}

expect_file_contains() {
  local file="$1"
  local needle="$2"
  local msg="$3"
  if ! grep -Fq -- "$needle" "$file"; then
    fail "$msg (missing: '$needle')"
  fi
}

expect_file_matches() {
  local file="$1"
  local regex="$2"
  local msg="$3"
  if ! grep -Eq -- "$regex" "$file"; then
    fail "$msg (regex mismatch: '$regex')"
  fi
}

run_test() {
  TMP="$(mktemp -d "${TMPDIR:-/tmp}/prepare-release-test.XXXXXX")"
  mkdir -p "$TMP/scripts"
  mkdir -p "$TMP/scripts/release"
  cp "$SCRIPT" "$TMP/scripts/prepare-release.sh"
  cp "$ROOT/scripts/release/changelog.py" "$TMP/scripts/release/changelog.py"
  chmod +x "$TMP/scripts/prepare-release.sh"

  pushd "$TMP" >/dev/null || exit 1
}

finish_test() {
  popd >/dev/null || exit 1
  rm -rf "$TMP"
}

# -----------------------------------------------------------------------------
# TEST 1: Basic Release Flow
# -----------------------------------------------------------------------------
test_basic_flow() {
  echo "Running test_basic_flow"

  run_test

  cat > CHANGELOG.md <<'EOF'
## Unreleased

- Added new Indicator ABC.

EOF

  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<dependency>
  <artifactId>ta4j-core</artifactId>
  <version>0.0.1</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->

<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<dependency>
  <artifactId>ta4j-core</artifactId>
  <version>0.0.2-SNAPSHOT</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->

<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<dependency>
  <artifactId>ta4j-examples</artifactId>
  <version>0.0.1</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->

<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<dependency>
  <artifactId>ta4j-examples</artifactId>
  <version>0.0.2-SNAPSHOT</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF

  OUT="$(scripts/prepare-release.sh 1.3.0)"

  expect_contains "$OUT" "release_version=1.3.0" "script should print release version"
  expect_contains "$OUT" "release_notes_file=release/1.3.0.md" "script should print release notes file path"

  expect_file_contains CHANGELOG.md "## Unreleased" "Unreleased should be preserved"
  expect_file_contains CHANGELOG.md "- _No changes yet._" "Unreleased should be reset with placeholder"

  if grep -Fq 'Added new Indicator ABC.' CHANGELOG.md; then
    fail "released notes should not remain in CHANGELOG.md"
  fi

  expect_file_contains release/1.3.0.md "Added new Indicator ABC." "release notes file should include notes"
  expect_file_matches release/1.3.0.md "^## 1\\.3\\.0 \\([0-9]{4}-[0-9]{2}-[0-9]{2}\\)" "release notes should have correct header"

  expect_file_contains README.md "<version>1.3.0</version>" "README version should be updated"
  expect_file_contains README.md "<version>1.3.1-SNAPSHOT</version>" "README snapshot version should be incremented and preserved"
  expect_file_contains README.md '[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)' "badge must remain bound to published releases during candidate preparation"
  if grep -Fq 'releases/tag/1.3.0' README.md || grep -Fq 'badge/Version-1.3.0' README.md; then
    fail "a prepared candidate must not change the published version badge"
  fi
  cp release/1.3.0.md original-notes.md
  if scripts/prepare-release.sh 1.3.0 >/dev/null 2>&1; then
    fail "existing release notes must not be overwritten"
  fi
  cmp original-notes.md release/1.3.0.md || fail "existing release notes were modified"

  finish_test
  pass "test_basic_flow"
}

# -----------------------------------------------------------------------------
# TEST 2: Missing Unreleased Section
# -----------------------------------------------------------------------------
test_missing_unreleased() {
  echo "Running test_missing_unreleased"

  run_test

  cat > CHANGELOG.md <<'EOF'
## 1.2.0 (2023-12-01)
- Old release
EOF

  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->
<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->
<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->
<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF

  if scripts/prepare-release.sh 1.3.0 >/dev/null 2>&1; then
    fail "missing Unreleased heading must stop release"
  fi
  expect_file_contains CHANGELOG.md "- Old release" "history must survive validation failure"

  finish_test
  pass "test_missing_unreleased"
}

# -----------------------------------------------------------------------------
# TEST 3: Empty CHANGELOG
# -----------------------------------------------------------------------------
test_empty_changelog() {
  echo "Running test_empty_changelog"

  run_test

  printf '## Unreleased\n' > CHANGELOG.md
  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->
<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->
<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->
<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF

  OUT="$(scripts/prepare-release.sh 1.0.0)"

  expect_file_contains CHANGELOG.md "## Unreleased" "should add Unreleased"
  expect_file_contains release/1.0.0.md "## 1.0.0" "should add release notes"
  expect_file_contains CHANGELOG.md "- _No changes yet._" "should add placeholder"

  finish_test
  pass "test_empty_changelog"
}

# -----------------------------------------------------------------------------
# TEST 4: Snapshot Version Increment (major.minor.patch)
# -----------------------------------------------------------------------------
test_snapshot_patch_increment() {
  echo "Running test_snapshot_patch_increment"

  run_test

  cat > CHANGELOG.md <<'EOF'
## Unreleased

- Some change.
EOF

  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<dependency>
  <artifactId>ta4j-core</artifactId>
  <version>0.1</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->

<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<dependency>
  <artifactId>ta4j-core</artifactId>
  <version>0.2-SNAPSHOT</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->

<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<dependency>
  <artifactId>ta4j-examples</artifactId>
  <version>0.1</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->

<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<dependency>
  <artifactId>ta4j-examples</artifactId>
  <version>0.2-SNAPSHOT</version>
</dependency>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF

  scripts/prepare-release.sh 2.7.4 >/dev/null

  expect_file_contains README.md "<version>2.7.4</version>" "README stable version should be updated"
  expect_file_contains README.md "<version>2.7.5-SNAPSHOT</version>" "README snapshot version should increment patch and preserve suffix"

  finish_test
  pass "test_snapshot_patch_increment"
}

# -----------------------------------------------------------------------------
# TEST 5: Missing README Sentinel
# -----------------------------------------------------------------------------
test_missing_readme_sentinel() {
  echo "Running test_missing_readme_sentinel"

  run_test

  cat > CHANGELOG.md <<'EOF'
## Unreleased

- Some change.
EOF

  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<version>0.1</version>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->
EOF

  if scripts/prepare-release.sh 1.0.0 >/dev/null 2>&1; then
    fail "script should fail when README sentinels are missing"
  fi

  finish_test
  pass "test_missing_readme_sentinel"
}

# -----------------------------------------------------------------------------
# TEST 6: Invalid Release Version
# -----------------------------------------------------------------------------
test_invalid_release_version() {
  echo "Running test_invalid_release_version"

  run_test

  cat > CHANGELOG.md <<'EOF'
## Unreleased

- Some change.
EOF

  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<version>0.1</version>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->
<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<version>0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->
<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<version>0.1</version>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->
<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<version>0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF

  if scripts/prepare-release.sh 1.3 >/dev/null 2>&1; then
    fail "script should fail when release version is not major.minor.patch"
  fi

  expect_file_contains CHANGELOG.md "## Unreleased" "changelog should remain unchanged on version error"
  expect_file_contains CHANGELOG.md "- Some change." "changelog entries should remain unchanged on version error"

  finish_test
  pass "test_invalid_release_version"
}

# -----------------------------------------------------------------------------
test_repository_release_preparation() {
  echo "Running test_repository_release_preparation"
  run_test

  # Exercise the real pending changelog and README without touching the checkout.
  cp "$ROOT/CHANGELOG.md" "$ROOT/README.md" .
  cp -R "$ROOT/release" release
  if [[ -d "$ROOT/changelog.d" ]]; then
    cp -R "$ROOT/changelog.d" changelog.d
  fi
  local version
  version=$(python3 - "$ROOT/pom.xml" <<'PY'
import sys
from pathlib import Path
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
major, minor, patch = map(int, root.find("{*}version").text.removesuffix("-SNAPSHOT").split("."))
while Path(f"release/{major}.{minor}.{patch}.md").exists():
    patch += 1
print(f"{major}.{minor}.{patch}")
PY
)
  scripts/prepare-release.sh "$version" >/dev/null

  python3 - "$ROOT" "$version" <<'PY'
from pathlib import Path
import subprocess
import sys

root = Path(sys.argv[1])
version = sys.argv[2]
pending = subprocess.check_output(
    ["python3", str(root / "scripts/release/changelog.py"), "--root", str(root), "render"], text=True).strip()
if not pending:
    pending = "_No notable changes recorded._"
notes = Path(f"release/{version}.md").read_text()
assert notes.split("\n", 1)[1].strip() == pending, "Pending changes were not archived intact"
assert Path("CHANGELOG.md").read_text() == "## Unreleased\n\n- _No changes yet._\n"
for archive in (root / "release").glob("*.md"):
    assert (Path("release") / archive.name).read_bytes() == archive.read_bytes(), archive.name
PY
  finish_test
  pass "test_repository_release_preparation"
}

# -----------------------------------------------------------------------------
# TEST: changelog.d fragments merge with legacy Unreleased entries
# -----------------------------------------------------------------------------
write_fixture_readme() {
  cat > README.md <<'EOF'
[![Release version](https://img.shields.io/github/v/release/ta4j/ta4j?display_name=tag&color=blue&label=Version)](https://github.com/ta4j/ta4j/releases/latest)
<!-- TA4J_VERSION_BLOCK:core:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:core:stable:end -->
<!-- TA4J_VERSION_BLOCK:core:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:core:snapshot:end -->
<!-- TA4J_VERSION_BLOCK:examples:stable:begin -->
<version>0.0.1</version>
<!-- TA4J_VERSION_BLOCK:examples:stable:end -->
<!-- TA4J_VERSION_BLOCK:examples:snapshot:begin -->
<version>0.0.1-SNAPSHOT</version>
<!-- TA4J_VERSION_BLOCK:examples:snapshot:end -->
EOF
}

test_fragments_merge_with_unreleased() {
  echo "Running test_fragments_merge_with_unreleased"
  run_test
  write_fixture_readme

  cat > CHANGELOG.md <<'EOF'
## Unreleased

### Fixed

- Legacy fix.

### Added

- Legacy addition.
EOF
  mkdir changelog.d
  printf '# Fragments\n\nNot an entry.\n' > changelog.d/README.md
  printf '### Fixed\n\n- Fragment fix B.\n' > changelog.d/200-b.md
  printf '### Fixed\n\n- Fragment fix A.\n  continued line.\n\n### Security\n\n- Fragment security.\n' > changelog.d/100-a.md
  printf '### Performance\n\n- Faster thing.\n' > changelog.d/300-c.md

  scripts/prepare-release.sh 2.0.0 >/dev/null

  python3 - <<'PY'
from pathlib import Path
body = Path("release/2.0.0.md").read_text().split("\n", 2)[2]
expected = """### Added

- Legacy addition.

### Fixed

- Legacy fix.
- Fragment fix A.
  continued line.
- Fragment fix B.

### Security

- Fragment security.

### Performance

- Faster thing.
"""
assert body == expected, repr(body)
assert Path("CHANGELOG.md").read_text() == "## Unreleased\n\n- _No changes yet._\n"
assert sorted(p.name for p in Path("changelog.d").iterdir()) == ["README.md"]
PY
  finish_test
  pass "test_fragments_merge_with_unreleased"
}

test_invalid_fragment_stops_release() {
  echo "Running test_invalid_fragment_stops_release"
  run_test
  write_fixture_readme

  printf '## Unreleased\n\n- Legacy entry.\n' > CHANGELOG.md
  mkdir changelog.d
  printf -- '- Missing its section heading.\n' > changelog.d/bad.md

  if scripts/prepare-release.sh 2.0.0 >/dev/null 2>&1; then
    fail "a fragment without a ### heading must stop release"
  fi
  [[ ! -e release/2.0.0.md ]] || fail "no release notes may be written for an invalid fragment"
  [[ -f changelog.d/bad.md ]] || fail "fragments must survive a failed release"
  expect_file_contains CHANGELOG.md "- Legacy entry." "CHANGELOG.md must survive a failed release"
  if python3 scripts/release/changelog.py check >/dev/null 2>&1; then
    fail "check must reject a fragment without a ### heading"
  fi

  finish_test
  pass "test_invalid_fragment_stops_release"
}

test_fenced_headings_stay_in_entry() {
  echo "Running test_fenced_headings_stay_in_entry"
  run_test
  write_fixture_readme

  cat > CHANGELOG.md <<'EOF'
## Unreleased

### Fixed

- Legacy fix with an example:
```markdown
## 9.9.9
### Added
```
EOF
  mkdir changelog.d
  cat > changelog.d/fenced.md <<'EOF'
### Fixed

- Fragment fix with a shell example:
~~~bash
# comment
## also not a heading
~~~
EOF
  python3 scripts/release/changelog.py check || fail "fenced headings must not fail validation"

  scripts/prepare-release.sh 2.0.0 >/dev/null

  python3 - <<'PY'
from pathlib import Path
body = Path("release/2.0.0.md").read_text().split("\n", 2)[2]
expected = """### Fixed

- Legacy fix with an example:
```markdown
## 9.9.9
### Added
```
- Fragment fix with a shell example:
~~~bash
# comment
## also not a heading
~~~
"""
assert body == expected, repr(body)
PY
  finish_test
  pass "test_fenced_headings_stay_in_entry"
}

test_fence_edge_cases() {
  echo "Running test_fence_edge_cases"
  run_test
  printf '## Unreleased\n' > CHANGELOG.md
  mkdir changelog.d

  printf '### Added\n\n- Example:\n\n````markdown\n```java\n### Fixed\n```\n````\n' > changelog.d/nested.md
  printf '### Added\n\n- Info string:\n\n```text\n```java\n### Fixed\n```\n' > changelog.d/info.md
  printf '### Fixed\n\n- Indented code follows.\n\n      ```\n\n### Breaking\n\n- Real section.\n' > changelog.d/indented.md
  python3 - <<'PY'
import subprocess
out = subprocess.check_output(["python3", "scripts/release/changelog.py", "render"], text=True)
expected = """### Breaking

- Real section.

### Added

- Info string:

```text
```java
### Fixed
```
- Example:

````markdown
```java
### Fixed
```
````

### Fixed

- Indented code follows.

      ```
"""
assert out == expected, repr(out)
PY

  mkdir -p headings/changelog.d
  printf '## Unreleased\n\n### Fixed\n\n- Legacy.\n' > headings/CHANGELOG.md
  printf '  ### Fixed ###\n\n- Fragment.\n' > headings/changelog.d/h.md
  [[ "$(python3 scripts/release/changelog.py --root headings render)" == $'### Fixed\n\n- Legacy.\n- Fragment.' ]] \
    || fail "indented headings and closing hashes must merge with the same section"

  mkdir -p list-heading/changelog.d
  printf '## Unreleased\n' > list-heading/CHANGELOG.md
  printf '### Added\n\n- Entry with a heading:\n  - Nested detail.\n\n  ### Usage\n\n  Details.\n\n### Fixed\n\n- Fix.\n' > list-heading/changelog.d/l.md
  [[ "$(python3 scripts/release/changelog.py --root list-heading render)" == $'### Added\n\n- Entry with a heading:\n  - Nested detail.\n\n  ### Usage\n\n  Details.\n\n### Fixed\n\n- Fix.' ]] \
    || fail "a heading inside a list item must stay in that entry"

  mkdir -p code-item/changelog.d
  printf '## Unreleased\n' > code-item/CHANGELOG.md
  printf '### Fixed\n\n-     Indented code.\n\n      ```\n\n### Added\n\n- A real section.\n' > code-item/changelog.d/item.md
  local code_item_notes
  code_item_notes="$(python3 scripts/release/changelog.py --root code-item render)"
  [[ "${code_item_notes%%$'\n'*}" == '### Added' ]] \
    || fail "backticks indented past a code-starting list item are indented code, not a fence"

  mkdir -p nbsp/changelog.d
  printf '## Unreleased\n' > nbsp/CHANGELOG.md
  printf '### Added\n\n- No-break space:\n\n```\n```\xc2\xa0\n### Fixed\n```\n' > nbsp/changelog.d/nbsp.md
  python3 scripts/release/changelog.py --root nbsp check 2>/dev/null \
    || fail "a fence followed by a no-break space must not close the block"

  mkdir -p thematic-break/changelog.d
  printf '## Unreleased\n' > thematic-break/CHANGELOG.md
  printf '### Fixed\n\n- First fix.\n\n* * *\n\n  ### Added\n\n- Addition.\n' > thematic-break/changelog.d/t.md
  local thematic_notes
  thematic_notes="$(python3 scripts/release/changelog.py --root thematic-break render)"
  [[ "${thematic_notes%%$'\n'*}" == '### Added' ]] \
    || fail "a thematic break must end the list item so the next heading starts a section"

  mkdir -p inline-code/changelog.d
  printf '## Unreleased\n' > inline-code/CHANGELOG.md
  printf '### Fixed\n\n- ```code``` now works.\n\n### Added\n\n- New API.\n' > inline-code/changelog.d/i.md
  local inline_notes
  inline_notes="$(python3 scripts/release/changelog.py --root inline-code render)" \
    || fail "inline code with triple backticks must not open a fence"
  [[ "${inline_notes%%$'\n'*}" == '### Added' ]] \
    || fail "a heading after triple-backtick inline code must start a section"

  mkdir -p nested-fence/changelog.d
  printf '## Unreleased\n' > nested-fence/CHANGELOG.md
  printf '### Fixed\n\n- Outer.\n  - Inner.\n      ```java\n      code();\n    ```\n\n### Added\n\n- New.\n' > nested-fence/changelog.d/n.md
  python3 scripts/release/changelog.py --root nested-fence check 2>/dev/null \
    || fail "a fence indented within a nested item's content must be recognized"

  mkdir -p deep-closer/changelog.d
  printf '## Unreleased\n' > deep-closer/CHANGELOG.md
  printf '### Added\n\n- Example:\n\n```\n    ```\n# Still code\n```\n' > deep-closer/changelog.d/d.md
  python3 scripts/release/changelog.py --root deep-closer check 2>/dev/null \
    || fail "a fence marker indented four spaces past its container must not close the fence"

  mkdir -p code-marker/changelog.d
  printf '## Unreleased\n' > code-marker/CHANGELOG.md
  printf '### Fixed\n\n- Outer.\n\n      - Literal code.\n\n        ```\n\n### Added\n\n- New.\n' > code-marker/changelog.d/c.md
  python3 scripts/release/changelog.py --root code-marker check 2>/dev/null \
    || fail "a list marker inside indented code must not start a nested level"

  mkdir -p html-comment/changelog.d
  printf '## Unreleased\n\n### Changed\n\n- Legacy.\n\n<!--\n### Fixed\nLegacy note.\n-->\n' > html-comment/CHANGELOG.md
  printf '### Fixed\n\n- Fix behavior.\n\n<!--\n### Added\nInternal note.\n-->\n' > html-comment/changelog.d/h.md
  [[ "$(python3 scripts/release/changelog.py --root html-comment render)" == $'### Changed\n\n- Legacy.\n\n<!--\n### Fixed\nLegacy note.\n-->\n\n### Fixed\n\n- Fix behavior.\n\n<!--\n### Added\nInternal note.\n-->' ]] \
    || fail "headings inside HTML comments must stay in their entry"
  printf '### Fixed\n\n- Fix.\n\n<!-- unclosed\n' > html-comment/changelog.d/h.md
  if python3 scripts/release/changelog.py --root html-comment check >/dev/null 2>&1; then
    fail "check must reject an unclosed HTML comment"
  fi

  printf '### Fixed\n\n- Document the HTML syntax:\n\n      <!-- literal delimiter\n' > html-comment/changelog.d/h.md
  python3 scripts/release/changelog.py --root html-comment check 2>/dev/null \
    || fail "a comment delimiter inside indented code must stay literal"

  mkdir -p item-fence/changelog.d
  printf '## Unreleased\n' > item-fence/CHANGELOG.md
  printf '### Added\n\n- ```java\n  code();\n  ```\n\n### Fixed\n\n- Fix.\n' > item-fence/changelog.d/item-fence.md
  local item_fence_notes
  item_fence_notes="$(python3 scripts/release/changelog.py --root item-fence render)" \
    || fail "a fence opening on a list-item line must be recognized"
  [[ "$item_fence_notes" == *$'  ```\n\n### Fixed\n\n- Fix.' ]] \
    || fail "a fence opening on a list-item line must close at its indented closing fence"

  printf '### Added\n\n- Unclosed:\n\n```bash\n# example\n' > changelog.d/unclosed.md
  if python3 scripts/release/changelog.py check >/dev/null 2>&1; then
    fail "check must reject an unclosed code fence"
  fi

  finish_test
  pass "test_fence_edge_cases"
}

main() {
  test_basic_flow
  test_missing_unreleased
  test_empty_changelog
  test_snapshot_patch_increment
  test_missing_readme_sentinel
  test_invalid_release_version
  test_repository_release_preparation
  test_fragments_merge_with_unreleased
  test_invalid_fragment_stops_release
  test_fenced_headings_stay_in_entry
  test_fence_edge_cases

  echo "All tests passed."
}

main "$@"
