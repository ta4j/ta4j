#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

fail() { echo "[FAIL] $1" >&2; exit 1; }
pass() { echo "[PASS] $1"; }

TMP="$(mktemp -d "${TMPDIR:-/tmp}/javadoc-preflight.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/scripts/release"
cp "$ROOT/scripts/javadoc-preflight.sh" "$TMP/scripts/"
cp "$ROOT/scripts/release/release_helpers.sh" "$TMP/scripts/release/"
printf '# accepted debt\n' > "$TMP/scripts/release/javadoc-warning-baseline.txt"

cat > "$TMP/mvnw" <<'M'
#!/usr/bin/env bash
printf '%s\n' "$*" > "$MVN_ARGS_FILE"
[[ -n "${MVN_OUTPUT:-}" ]] && printf '%s\n' "$MVN_OUTPUT"
exit "${MVN_EXIT:-0}"
M
chmod +x "$TMP/mvnw"

run_preflight() {
  MVN_ARGS_FILE="$TMP/mvn.args" "$TMP/scripts/javadoc-preflight.sh" > "$TMP/out.log" 2>&1
}

WARNING_LINE='[WARNING] /work/ta4j-core/src/main/java/org/ta4j/core/Foo.java:12: warning: unknown tag. Unregistered custom tag?'

MVN_OUTPUT="" MVN_EXIT=0 run_preflight || fail "clean Javadoc output should pass"
grep -Fq -- '-Pproduction-release' "$TMP/mvn.args" || fail "pre-flight must use the production-release profile"
grep -Fq -- 'javadoc:javadoc' "$TMP/mvn.args" || fail "pre-flight must run javadoc:javadoc"
if grep -Fq -- '-pl' "$TMP/mvn.args"; then fail "pre-flight must cover the whole reactor"; fi
pass "clean output passes with the whole-reactor production-release command"

if MVN_OUTPUT="$WARNING_LINE" MVN_EXIT=0 run_preflight; then
  fail "a new Javadoc warning should fail the pre-flight"
fi
grep -Fq 'New Javadoc warning' "$TMP/out.log" || fail "new warning should be reported"
pass "new warning is rejected"

printf '%s\n' 'ta4j-core/src/main/java/org/ta4j/core/Foo.java: warning: unknown tag. Unregistered custom tag?' >> "$TMP/scripts/release/javadoc-warning-baseline.txt"
MVN_OUTPUT="$WARNING_LINE" MVN_EXIT=0 run_preflight || fail "a baselined warning should pass"
pass "baselined warning is accepted"

if MVN_OUTPUT="" MVN_EXIT=1 run_preflight; then
  fail "a Maven failure should fail the pre-flight"
fi
pass "Maven failure propagates through tee"
