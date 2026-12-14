#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/scripts/run-full-build-quiet.sh"
SCRIPT_PS="$ROOT/scripts/run-full-build-quiet.ps1"

cleanup() {
  if [[ -n "${TMP:-}" && -d "$TMP" ]]; then
    rm -rf "$TMP"
  fi
}
trap cleanup EXIT

fail() { echo "[FAIL] $1" >&2; exit 1; }
pass() { echo "[PASS] $1"; }

expect_contains() {
  local haystack="$1"
  local needle="$2"
  local msg="$3"
  if ! grep -Fq -- "$needle" <<<"$haystack"; then
    fail "$msg (missing: '$needle')"
  fi
}

expect_not_contains() {
  local haystack="$1"
  local needle="$2"
  local msg="$3"
  if grep -Fq -- "$needle" <<<"$haystack"; then
    fail "$msg (unexpected: '$needle')"
  fi
}

expect_file_contains_line() {
  local file="$1"
  local needle="$2"
  local msg="$3"
  if ! grep -Fxq -- "$needle" "$file"; then
    fail "$msg (missing exact arg: '$needle')"
  fi
}

expect_file_not_contains_line() {
  local file="$1"
  local needle="$2"
  local msg="$3"
  if grep -Fxq -- "$needle" "$file"; then
    fail "$msg (unexpected exact arg: '$needle')"
  fi
}

create_test_repo() {
  TMP="$(mktemp -d "${TMPDIR:-/tmp}/quiet-build-test.XXXXXX")"
  mkdir -p "$TMP/scripts" "$TMP/bin"
  cp "$SCRIPT" "$TMP/scripts/run-full-build-quiet.sh"
  cp "$ROOT/scripts/run-script-checks.sh" "$TMP/scripts/run-script-checks.sh"
  cp "$SCRIPT_PS" "$TMP/scripts/run-full-build-quiet.ps1"
  chmod +x "$TMP/scripts/run-full-build-quiet.sh"
  pushd "$TMP" >/dev/null || exit 1
}

finish_test_repo() {
  popd >/dev/null || exit 1
  rm -rf "$TMP"
}

write_fake_maven() {
  cat > "$TMP/bin/mvn" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
echo "[INFO] Scanning for projects..."
echo "ordinary noise that should stay out of stdout"
echo "[WARNING] Useful warning"
echo "[WARNING] Useful warning"
echo "[WARNING] Tests run: 4, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 0.01 s -- in SkippedFixtureTest"
if [[ "${FAKE_MAVEN_CAPS:-0}" == "1" ]]; then
  for index in $(seq 1 14); do
    echo "[WARNING] capped fixture warning ${index}"
  done
  for index in $(seq 1 14); do
    echo "unexpected fixture diagnostic ${index}"
  done
fi
if [[ "${FAKE_MAVEN_UNFORMATTED:-0}" == "1" ]]; then
  for arg in "$@"; do
    if [[ "$arg" == "spotless:apply" ]]; then
      echo formatted > "$FAKE_SOURCE_FILE"
    elif [[ "$arg" == "spotless:check" ]]; then
    echo "[ERROR] File has not been previously formatted."
    echo "[INFO] BUILD FAILURE"
    exit 8
  fi
  done
fi
if [[ "${FAKE_MAVEN_JACOCO:-0}" == "1" ]]; then
  mkdir -p ta4j-core/target/site/jacoco
  cat > ta4j-core/target/site/jacoco/jacoco.csv <<'CSV'
GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED,LINE_COVERED,COMPLEXITY_MISSED,COMPLEXITY_COVERED,METHOD_MISSED,METHOD_COVERED
Ta4j Core,org.ta4j.fixture,Example,25,75,1,1,2,8,0,0,0,0
CSV
  mkdir -p .agents/worktrees/stale/ta4j-core/target/site/jacoco
  cat > .agents/worktrees/stale/ta4j-core/target/site/jacoco/jacoco.csv <<'CSV'
GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED,LINE_COVERED,COMPLEXITY_MISSED,COMPLEXITY_COVERED,METHOD_MISSED,METHOD_COVERED
Stale Worktree,org.ta4j.fixture,Example,90,10,9,1,9,1,0,0,0,0
CSV
fi
if [[ "${FAKE_MAVEN_SUCCESS_UNEXPECTED:-0}" == "1" ]]; then
  echo "java.lang.IllegalStateException: suspicious success diagnostic"
  echo "    at org.ta4j.Fixture.run(Fixture.java:42)"
  echo "unexpected fixture success diagnostic"
fi
if [[ "${FAKE_MAVEN_SPOTBUGS:-0}" == "1" ]]; then
  mkdir -p ta4j-core/target
  cat > ta4j-core/target/spotbugsXml.xml <<'XML'
<BugCollection><BugInstance type="CT_CONSTRUCTOR_THROW" priority="2"><LongMessage>Exception thrown in class Example at new Example(int) will leave the constructor.</LongMessage><SourceLine sourcepath="org/ta4j/Example.java" start="51" end="51"/></BugInstance></BugCollection>
XML
  echo "[ERROR] Failed to execute goal com.github.spotbugs:spotbugs-maven-plugin:check on project ta4j-core: failed with 1 bugs and 0 errors"
  exit 9
fi
if [[ "${FAKE_MAVEN_FAIL:-0}" == "1" ]]; then
  echo "[INFO] Tests run: 2, Failures: 1, Errors: 0, Skipped: 0"
  echo "[INFO] Reactor Summary for fake-ta4j 1.0.0-SNAPSHOT:"
  echo "[INFO] fake-ta4j ................................ FAILURE [  0.001 s]"
  echo "[ERROR] Failed to execute goal org.apache.maven.plugins:maven-surefire-plugin:test on project fake-ta4j: There are test failures."
  echo "[ERROR] Tests run: 2, Failures: 1, Errors: 0, Skipped: 0"
  echo "[ERROR] Please refer to /tmp/fake/target/surefire-reports for the individual test results."
  echo "[ERROR] PMD Failure: AvoidDuplicateLiterals in Example.java"
  echo "[ERROR] JaCoCo rule violated: branch coverage ratio is 0.70, expected minimum is 0.80"
  echo "java.lang.IllegalArgumentException: fixture failure"
  echo "    at org.ta4j.Fixture.fail(Fixture.java:17)"
  echo "[INFO] BUILD FAILURE"
  exit 7
fi
echo "[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 1"
echo "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.01 s -- in ExampleTest"
echo "[INFO] Reactor Summary for fake-ta4j 1.0.0-SNAPSHOT:"
echo "[INFO] fake-ta4j ................................ SUCCESS [  0.001 s]"
echo "[INFO] BUILD SUCCESS"
EOF
  chmod +x "$TMP/bin/mvn"
}

run_quiet_build() {
  export PATH="$TMP/bin:$PATH"
  export FAKE_MAVEN_ARGS="$TMP/maven-args.txt"
  export QUIET_BUILD_TIMEOUT_SECONDS="${QUIET_BUILD_TIMEOUT_SECONDS:-180}"
  export QUIET_BUILD_STALL_SECONDS="${QUIET_BUILD_STALL_SECONDS:-$QUIET_BUILD_TIMEOUT_SECONDS}"
  export BASH_ENV=/dev/null
  "$@"
}

latest_log_from_output() {
  local output="$1"
  sed -n 's/^Log: //p' <<<"$output" | tail -n 1
}

test_default_invocation_uses_local_repair_gate() {
  echo "Running test_default_invocation_uses_local_repair_gate"
  create_test_repo
  write_fake_maven

  local output
  output="$(run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "Build: success" "default invocation should surface final build status"
  expect_not_contains "$output" "Using system Maven from PATH: mvn" "script should not print Maven selection chatter"
  expect_not_contains "$output" "Maven goals:" "script should not print Maven goal chatter"
  expect_not_contains "$output" "[INFO] BUILD SUCCESS" "script should not print INFO-level Maven success lines"
  expect_file_contains_line "$TMP/maven-args.txt" "clean" "default invocation should clean generated output"
  expect_file_contains_line "$TMP/maven-args.txt" "license:format" "default invocation should repair license headers"
  expect_file_contains_line "$TMP/maven-args.txt" "spotless:apply" "default invocation should repair formatting"
  expect_file_contains_line "$TMP/maven-args.txt" "verify" "default invocation should pass verify"
  expect_file_contains_line "$TMP/maven-args.txt" "-Dta4j.excludedTestTags=analysis-demo,benchmark,requires-cuda,requires-metal,requires-opencl,requires-display,requires-headless" "default invocation should include hosted non-demo tests"
  expect_file_not_contains_line "$TMP/maven-args.txt" "license:check" "default invocation should not duplicate hosted license validation"
  expect_file_not_contains_line "$TMP/maven-args.txt" "spotless:check" "default invocation should not duplicate hosted format validation"
  expect_file_not_contains_line "$TMP/maven-args.txt" "install" "default invocation should not add a non-CI lifecycle phase"

  finish_test_repo
  pass "test_default_invocation_uses_local_repair_gate"
}

test_default_invocation_works_with_system_bash_without_extra_args() {
  echo "Running test_default_invocation_works_with_system_bash_without_extra_args"
  create_test_repo
  write_fake_maven

  local output
  output="$(run_quiet_build /bin/bash scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "Build: success" "default invocation should work under system Bash without extra Maven args"
  expect_file_contains_line "$TMP/maven-args.txt" "-Dta4j.excludedTestTags=analysis-demo,benchmark,requires-cuda,requires-metal,requires-opencl,requires-display,requires-headless" "default invocation should include hosted non-demo tests"
  expect_file_contains_line "$TMP/maven-args.txt" "verify" "default invocation should still pass verify"

  finish_test_repo
  pass "test_default_invocation_works_with_system_bash_without_extra_args"
}

test_preflight_only_runs_repository_checks_without_maven() {
  echo "Running test_preflight_only_runs_repository_checks_without_maven"
  create_test_repo
  write_fake_maven
  mkdir -p "$TMP/.github/workflows" "$TMP/scripts/tests"
  cat > "$TMP/bin/actionlint" <<'EOF'
#!/usr/bin/env bash
if [[ "${1:-}" == "-version" ]]; then
  echo "1.7.12"
  exit 0
fi
echo actionlint > "$FAKE_ACTIONLINT_MARKER"
EOF
  chmod +x "$TMP/bin/actionlint"
  cat > "$TMP/scripts/tests/test_fixture.sh" <<'EOF'
#!/usr/bin/env bash
echo fixture > "$FAKE_FIXTURE_MARKER"
EOF

  export FAKE_ACTIONLINT_MARKER="$TMP/actionlint-ran.txt"
  export FAKE_FIXTURE_MARKER="$TMP/fixture-ran.txt"
  local output
  output="$(run_quiet_build scripts/run-full-build-quiet.sh --preflight-only)"

  expect_contains "$output" "Script/action checks: success" "preflight-only mode should report a compact final status"
  expect_not_contains "$output" "fixture" "preflight-only mode should not replay successful fixture chatter"
  [[ -f "$FAKE_ACTIONLINT_MARKER" ]] || fail "preflight-only mode should run actionlint"
  [[ -f "$FAKE_FIXTURE_MARKER" ]] || fail "preflight-only mode should run script fixtures"
  [[ ! -f "$TMP/maven-args.txt" ]] || fail "preflight-only mode must not invoke Maven"

  finish_test_repo
  pass "test_preflight_only_runs_repository_checks_without_maven"
}

test_maven_entrypoints_never_run_script_checks() {
  create_test_repo
  write_fake_maven
  mkdir -p "$TMP/.github/workflows" "$TMP/scripts/tests"
  printf '#!/usr/bin/env bash\nexit 99\n' > "$TMP/bin/actionlint"
  chmod +x "$TMP/bin/actionlint"
  printf '#!/usr/bin/env bash\nexit 98\n' > "$TMP/scripts/tests/test_must_not_run.sh"
  local mode output
  for mode in default validate focused; do
    case "$mode" in
      default) output="$(run_quiet_build scripts/run-full-build-quiet.sh)" ;;
      validate) output="$(run_quiet_build scripts/run-full-build-quiet.sh --validate-only)" ;;
      focused) output="$(run_quiet_build scripts/run-full-build-quiet.sh --goals test)" ;;
    esac
    expect_contains "$output" 'Build: success' "$mode Maven must not require successful actionlint or script fixtures"
  done
  finish_test_repo
  pass "test_maven_entrypoints_never_run_script_checks"
}

test_default_gate_repairs_unformatted_source() {
  echo "Running test_default_gate_repairs_unformatted_source"
  create_test_repo
  write_fake_maven
  local source_file="$TMP/Unformatted.java"
  echo unformatted > "$source_file"

  local output
  output="$(FAKE_MAVEN_UNFORMATTED=1 FAKE_SOURCE_FILE="$source_file" run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "Build: success" "local repair gate should continue through verify"
  expect_file_contains_line "$source_file" "formatted" "default gate should repair unformatted source"

  finish_test_repo
  pass "test_default_gate_repairs_unformatted_source"
}

test_validate_only_rejects_unformatted_source_without_repairing_it() {
  echo "Running test_validate_only_rejects_unformatted_source_without_repairing_it"
  create_test_repo
  write_fake_maven
  local source_file="$TMP/Unformatted.java"
  echo unformatted > "$source_file"

  local output
  if output="$(FAKE_MAVEN_UNFORMATTED=1 FAKE_SOURCE_FILE="$source_file" run_quiet_build scripts/run-full-build-quiet.sh --validate-only 2>&1)"; then
    fail "validate-only gate should reject unformatted source"
  fi

  expect_contains "$output" "[ERROR] File has not been previously formatted." "format validation error should be visible"
  expect_contains "$output" "Build: failed" "format validation failure should be summarized"
  expect_file_contains_line "$source_file" "unformatted" "validate-only gate must leave unformatted source unchanged"
  expect_file_contains_line "$TMP/maven-args.txt" "license:check" "validate-only should check license headers"
  expect_file_contains_line "$TMP/maven-args.txt" "spotless:check" "validate-only should validate formatting"
  expect_file_not_contains_line "$TMP/maven-args.txt" "license:format" "validate-only must not repair license headers"
  expect_file_not_contains_line "$TMP/maven-args.txt" "spotless:apply" "validate-only must not repair formatting"

  finish_test_repo
  pass "test_validate_only_rejects_unformatted_source_without_repairing_it"
}


test_goals_override_and_maven_args_passthrough() {
  echo "Running test_goals_override_and_maven_args_passthrough"
  create_test_repo
  write_fake_maven

  local output
  output="$(run_quiet_build scripts/run-full-build-quiet.sh --goals "test jacoco:report jacoco:check" -- -pl ta4j-core -am -Dgroups=integration)"

  expect_contains "$output" "Build: success" "custom goals should complete successfully"
  expect_not_contains "$output" "Maven goals:" "custom goals should not be printed as progress chatter"
  expect_file_contains_line "$TMP/maven-args.txt" "test" "custom test goal should be passed"
  expect_file_contains_line "$TMP/maven-args.txt" "jacoco:report" "custom jacoco report goal should be passed"
  expect_file_contains_line "$TMP/maven-args.txt" "jacoco:check" "custom jacoco check goal should be passed"
  expect_file_contains_line "$TMP/maven-args.txt" "-pl" "module selector should be passed through"
  expect_file_contains_line "$TMP/maven-args.txt" "ta4j-core" "module name should be passed through"
  expect_file_contains_line "$TMP/maven-args.txt" "-am" "also-make flag should be passed through"
  expect_file_contains_line "$TMP/maven-args.txt" "-Dgroups=integration" "tag selector should be passed through"
  expect_file_not_contains_line "$TMP/maven-args.txt" "verify" "custom goals should replace default verify"

  finish_test_repo
  pass "test_goals_override_and_maven_args_passthrough"
}

test_noise_is_logged_but_not_printed() {
  echo "Running test_noise_is_logged_but_not_printed"
  create_test_repo
  write_fake_maven

  local output
  output="$(run_quiet_build scripts/run-full-build-quiet.sh)"
  local log_file
  log_file="$(latest_log_from_output "$output")"

  expect_contains "$output" "[WARNING] Useful warning" "warning lines should pass through"
  expect_not_contains "$output" "Warnings summary:" "warning digest should not be printed"
  expect_not_contains "$output" "[INFO] BUILD SUCCESS" "INFO-level build result should not be printed"
  expect_not_contains "$output" "Reactor summary:" "reactor summary should not be printed"
  expect_contains "$output" "Tests run: 2, Failures: 0, Errors: 0, Skipped: 1" "aggregate test summary should be visible"
  expect_not_contains "$output" "ordinary noise that should stay out of stdout" "ordinary Maven noise should be filtered from stdout"
  if [[ -z "$log_file" || ! -f "$log_file" ]]; then
    fail "quiet build should report an existing full log path"
  fi
  if ! grep -Fq "ordinary noise that should stay out of stdout" "$log_file"; then
    fail "full log should contain filtered Maven noise"
  fi

  finish_test_repo
  pass "test_noise_is_logged_but_not_printed"
}

test_jacoco_coverage_is_reported_when_available() {
  echo "Running test_jacoco_coverage_is_reported_when_available"
  create_test_repo
  write_fake_maven

  local output
  output="$(FAKE_MAVEN_JACOCO=1 run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "JaCoCo: Ta4j Core line 80.00%, branch 50.00%, instruction 75.00%" "coverage footer should summarize generated JaCoCo CSV"
  expect_not_contains "$output" "JaCoCo: Stale Worktree" "coverage footer should ignore nested worktree JaCoCo CSV files"

  finish_test_repo
  pass "test_jacoco_coverage_is_reported_when_available"
}

test_unexpected_success_output_stays_in_log() {
  echo "Running test_unexpected_success_output_stays_in_log"
  create_test_repo
  write_fake_maven

  local output
  output="$(FAKE_MAVEN_SUCCESS_UNEXPECTED=1 run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "Build: success" "suspicious success should preserve Maven result"
  expect_not_contains "$output" "Unexpected output summary:" "unexpected summary should not be printed"
  expect_not_contains "$output" "java.lang.IllegalStateException: suspicious success diagnostic" "non-warning diagnostics should stay in the full log"
  expect_not_contains "$output" "unexpected fixture success diagnostic" "non-warning diagnostics should stay in the full log"

  finish_test_repo
  pass "test_unexpected_success_output_stays_in_log"
}

test_failure_output_passes_through_errors_without_digest() {
  echo "Running test_failure_output_passes_through_errors_without_digest"
  create_test_repo
  write_fake_maven

  local output
  if output="$(FAKE_MAVEN_FAIL=1 run_quiet_build scripts/run-full-build-quiet.sh 2>&1)"; then
    fail "failing fake Maven should make quiet build fail"
  fi

  expect_contains "$output" "[ERROR] Failed to execute goal" "failure should pass through Maven ERROR lines"
  expect_contains "$output" "[ERROR] Tests run: 2, Failures: 1, Errors: 0, Skipped: 0" "failure should pass through test ERROR lines"
  expect_contains "$output" "[ERROR] PMD Failure: AvoidDuplicateLiterals in Example.java" "failure should pass through quality ERROR lines"
  expect_contains "$output" "[ERROR] JaCoCo rule violated: branch coverage ratio is 0.70, expected minimum is 0.80" "failure should pass through JaCoCo ERROR lines"
  expect_contains "$output" "Build: failed" "failure should print compact final status"
  expect_contains "$output" "Log:" "failure should still report the raw log path"
  expect_not_contains "$output" "Failure digest:" "failure digest should not be printed"
  expect_not_contains "$output" "Maven error tail:" "Maven error tail should not be printed"

  finish_test_repo
  pass "test_failure_output_passes_through_errors_without_digest"
}

test_spotbugs_findings_are_printed_on_failure() {
  echo "Running test_spotbugs_findings_are_printed_on_failure"
  create_test_repo
  write_fake_maven

  local output
  if output="$(FAKE_MAVEN_SPOTBUGS=1 run_quiet_build scripts/run-full-build-quiet.sh 2>&1)"; then
    fail "SpotBugs failure should make quiet build fail"
  fi

  expect_contains "$output" "[ERROR] SpotBugs CT_CONSTRUCTOR_THROW (priority 2) at org/ta4j/Example.java:51: Exception thrown in class Example" "SpotBugs finding should be printed"

  finish_test_repo
  pass "test_spotbugs_findings_are_printed_on_failure"
}

test_warning_passthrough_has_no_digest_cap() {
  echo "Running test_warning_passthrough_has_no_digest_cap"
  create_test_repo
  write_fake_maven

  local output
  output="$(FAKE_MAVEN_CAPS=1 run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "[WARNING] capped fixture warning 14" "warning lines should pass through without a digest cap"
  expect_not_contains "$output" "more unique warning(s); see full log" "warning digest should not report omitted warnings"
  expect_not_contains "$output" "Unexpected output summary:" "unexpected digest should not be printed"
  expect_not_contains "$output" "unexpected fixture diagnostic 14" "ordinary diagnostics should stay in the full log"

  finish_test_repo
  pass "test_warning_passthrough_has_no_digest_cap"
}

test_maven_wrapper_is_preferred_when_present() {
  echo "Running test_maven_wrapper_is_preferred_when_present"
  create_test_repo
  write_fake_maven
  cat > "$TMP/mvnw" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
echo "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0"
echo "[INFO] BUILD SUCCESS"
EOF
  chmod +x "$TMP/mvnw"

  local output
  output="$(run_quiet_build scripts/run-full-build-quiet.sh -- -Dspotbugs.skip=true -Djacoco.skip=true)"

  expect_contains "$output" "Build: success" "wrapper invocation should complete successfully"
  expect_not_contains "$output" "Using Maven Wrapper: ./mvnw" "script should not print Maven wrapper chatter"
  expect_file_contains_line "$TMP/maven-args.txt" "-Dspotbugs.skip=true" "SpotBugs skip flag should pass through"
  expect_file_contains_line "$TMP/maven-args.txt" "-Djacoco.skip=true" "JaCoCo skip flag should pass through"
  expect_file_contains_line "$TMP/maven-args.txt" "verify" "wrapper invocation should still default to verify"

  finish_test_repo
  pass "test_maven_wrapper_is_preferred_when_present"
}

test_progressing_build_is_not_killed_at_timeout_boundary() {
  echo "Running test_progressing_build_is_not_killed_at_timeout_boundary"
  create_test_repo
  local watchdog_clock="$TMP/watchdog-clock"
  local progress_ready="$TMP/progress-ready"
  local baseline_sampled="$TMP/baseline-sampled"
  printf '%s\n' 0 > "$watchdog_clock"
  cat > "$TMP/bin/wc" <<'EOF'
#!/usr/bin/env bash
while [[ ! -f "$QUIET_BUILD_TEST_PROGRESS_READY_FILE" ]]; do
  /bin/sleep 0.01
done
size="$(/usr/bin/wc "$@")"
: > "$QUIET_BUILD_TEST_BASELINE_SAMPLED_FILE"
printf '%s\n' "$size"
EOF
  cat > "$TMP/bin/mvn" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
echo "[INFO] Slow fixture started"
echo "[INFO] Slow fixture still progressing"
printf '%s\n' 3 > "${QUIET_BUILD_TEST_CLOCK_FILE}.next"
/bin/mv "${QUIET_BUILD_TEST_CLOCK_FILE}.next" "$QUIET_BUILD_TEST_CLOCK_FILE"
: > "$QUIET_BUILD_TEST_PROGRESS_READY_FILE"
while [[ ! -f "$QUIET_BUILD_TEST_BASELINE_SAMPLED_FILE" ]]; do
  /bin/sleep 0.01
done
/bin/sleep 0.05
echo "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"
echo "[INFO] BUILD SUCCESS"
EOF
  chmod +x "$TMP/bin/mvn" "$TMP/bin/wc"

  local output
  output="$(QUIET_BUILD_TIMEOUT_SECONDS=1 QUIET_BUILD_STALL_SECONDS=3 \
    QUIET_BUILD_TEST_CLOCK_FILE="$watchdog_clock" \
    QUIET_BUILD_TEST_WATCHDOG_POLL_SECONDS=0.01 \
    QUIET_BUILD_TEST_PROGRESS_READY_FILE="$progress_ready" \
    QUIET_BUILD_TEST_BASELINE_SAMPLED_FILE="$baseline_sampled" \
    run_quiet_build scripts/run-full-build-quiet.sh)"

  expect_contains "$output" "Build: success" "progressing Maven output should extend the watchdog past the hard timeout boundary"
  expect_file_contains_line "$TMP/maven-args.txt" "verify" "progressing timeout fixture should still run the canonical Maven command"

  finish_test_repo
  pass "test_progressing_build_is_not_killed_at_timeout_boundary"
}

test_continuously_progressing_build_is_killed_at_maximum() {
  echo "Running test_continuously_progressing_build_is_killed_at_maximum"
  create_test_repo
  cat > "$TMP/bin/mvn" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
while true; do
  echo "[INFO] Still printing"
  /bin/sleep 0.2
done
EOF
  chmod +x "$TMP/bin/mvn"

  local output
  if output="$(QUIET_BUILD_TIMEOUT_SECONDS=1 QUIET_BUILD_STALL_SECONDS=60 QUIET_BUILD_MAX_SECONDS=2 \
    run_quiet_build scripts/run-full-build-quiet.sh 2>&1)"; then
    fail "continuously printing fake Maven should still time out"
  fi

  expect_contains "$output" "maximum build time 2s" "timeout summary should name the maximum build time"

  finish_test_repo
  pass "test_continuously_progressing_build_is_killed_at_maximum"
}

test_watchdog_emits_configured_heartbeat_while_running() {
  echo "Running test_watchdog_emits_configured_heartbeat_while_running"
  create_test_repo
  cat > "$TMP/bin/mvn" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
echo "[INFO] Heartbeat fixture started"
sleep 2
echo "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"
echo "[INFO] BUILD SUCCESS"
EOF
  chmod +x "$TMP/bin/mvn"

  local output
  output="$(QUIET_BUILD_TIMEOUT_SECONDS=30 QUIET_BUILD_STALL_SECONDS=30 QUIET_BUILD_HEARTBEAT_SECONDS=1 run_quiet_build scripts/run-full-build-quiet.sh)"
  local log_file
  log_file="$(latest_log_from_output "$output")"

  expect_contains "$output" "[WARN] quiet build still running after" "watchdog should emit configured still-running heartbeat output"
  expect_contains "$output" "Build: success" "heartbeat fixture should still preserve successful Maven status"
  if [[ -z "$log_file" || ! -f "$log_file" ]]; then
    fail "heartbeat fixture should report an existing full log path"
  fi
  if ! grep -Fq "[WARN] quiet build still running after" "$log_file"; then
    fail "heartbeat line should be preserved in the full log"
  fi

  finish_test_repo
  pass "test_watchdog_emits_configured_heartbeat_while_running"
}

test_stalled_build_is_killed_after_no_progress_window() {
  echo "Running test_stalled_build_is_killed_after_no_progress_window"
  create_test_repo
  cat > "$TMP/bin/mvn" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$FAKE_MAVEN_ARGS"
echo "[INFO] Stalled fixture started"
sleep 5
echo "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"
echo "[INFO] BUILD SUCCESS"
EOF
  chmod +x "$TMP/bin/mvn"

  local output
  if output="$(QUIET_BUILD_TIMEOUT_SECONDS=1 QUIET_BUILD_STALL_SECONDS=1 run_quiet_build scripts/run-full-build-quiet.sh 2>&1)"; then
    fail "stalled fake Maven should make quiet build time out"
  fi

  expect_contains "$output" "Build: timed out after" "stalled build should report timeout"
  expect_contains "$output" "no output progress for" "timeout summary should include progress watchdog evidence"
  expect_contains "$output" "stall limit 1s" "timeout summary should include the configured no-progress limit"

  finish_test_repo
  pass "test_stalled_build_is_killed_after_no_progress_window"
}

test_powershell_entrypoint_classifier_parity() {
  local shell fixture="$ROOT/scripts/tests/test_run_full_build_quiet.ps1"
  if command -v pwsh >/dev/null 2>&1; then
    shell=pwsh
  elif command -v powershell.exe >/dev/null 2>&1; then
    shell=powershell.exe
    if command -v wslpath >/dev/null 2>&1; then
      fixture="$(wslpath -w "$fixture")"
    fi
  else
    echo "PowerShell runtime unavailable; native gate fixtures require pwsh or powershell.exe"
    return
  fi
  "$shell" -NoProfile -ExecutionPolicy Bypass -File "$fixture"
}

test_default_invocation_uses_local_repair_gate
test_default_invocation_works_with_system_bash_without_extra_args
test_preflight_only_runs_repository_checks_without_maven
test_maven_entrypoints_never_run_script_checks
test_default_gate_repairs_unformatted_source
test_validate_only_rejects_unformatted_source_without_repairing_it
test_goals_override_and_maven_args_passthrough
test_noise_is_logged_but_not_printed
test_jacoco_coverage_is_reported_when_available
test_unexpected_success_output_stays_in_log
test_failure_output_passes_through_errors_without_digest
test_spotbugs_findings_are_printed_on_failure
test_warning_passthrough_has_no_digest_cap
test_maven_wrapper_is_preferred_when_present
test_progressing_build_is_not_killed_at_timeout_boundary
test_watchdog_emits_configured_heartbeat_while_running
test_stalled_build_is_killed_after_no_progress_window
test_continuously_progressing_build_is_killed_at_maximum
test_powershell_entrypoint_classifier_parity

echo
echo "All quiet full-build script tests passed."
