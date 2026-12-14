#!/usr/bin/env bash
set -euo pipefail

UNAME_OUT="$(uname -s 2>/dev/null || echo unknown)"
RUNNING_IN_MINGW="false"
case "$UNAME_OUT" in
    CYGWIN*|MSYS*|MINGW*) RUNNING_IN_MINGW="true" ;;
esac

to_host_path() {
    local posix_path="$1"
    if [[ "$RUNNING_IN_MINGW" == "true" ]]; then
        if command -v cygpath >/dev/null 2>&1; then
            cygpath -w "$posix_path"
            return
        fi
        if [[ "$posix_path" =~ ^/([a-zA-Z])/(.*)$ ]]; then
            local drive="${BASH_REMATCH[1]}"
            local remainder="${BASH_REMATCH[2]}"
            drive="$(printf '%s' "$drive" | tr '[:lower:]' '[:upper:]')"
            if [[ -n "$remainder" ]]; then
                printf '%s:/%s' "$drive" "$remainder"
            else
                printf '%s:/' "$drive"
            fi
            return
        fi
    fi
    printf '%s' "$posix_path"
}

TMP_FILES=()
build_runner_pid=""
QUIET_BUILD_STDOUT_FD=3
exec 3>&1
cleanup() {
    if [[ -n "${build_runner_pid:-}" ]] && kill -0 "$build_runner_pid" >/dev/null 2>&1; then
        kill "$build_runner_pid" >/dev/null 2>&1 || true
    fi
    if [[ -n "${build_runner_pid:-}" ]]; then
        wait "$build_runner_pid" >/dev/null 2>&1 || true
    fi

    local file
    for file in "${TMP_FILES[@]:-}"; do
        if [[ -n "${file:-}" && -e "$file" ]]; then
            rm -f "$file"
        fi
    done
    exec 3>&- >/dev/null 2>&1 || true
}
trap cleanup SIGINT SIGTERM EXIT

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

LOG_DIR="$REPO_ROOT/.agents/logs"
mkdir -p "$LOG_DIR"

# Clean up old full build logs, keeping only the last 10
cleanup_old_logs() {
    local log_dir="$1"
    local keep_count=10
    if [[ ! -d "$log_dir" ]]; then
        return 0
    fi
    
    # Find all full-build-*.log files and sort by filename (which contains timestamp).
    # Filenames are in format: full-build-YYYYMMDD-HHMMSS.log; sorting alphabetically
    # gives chronological order (newest last). Bash globs stay portable across
    # GNU find and BSD find (macOS lacks -maxdepth).
    local -a log_files=()
    local entry
    for entry in "$log_dir"/full-build-*.log; do
        if [[ -f "$entry" ]]; then
            log_files+=("$entry")
        fi
    done
    if ((${#log_files[@]} == 0)); then
        return 0
    fi
    local sorted_files
    sorted_files="$(printf '%s\n' "${log_files[@]}" | sort || true)"
    if [[ -z "$sorted_files" ]]; then
        return 0
    fi
    local file_count
    file_count=$(printf '%s\n' "$sorted_files" | grep -c . || true)
    local delete_count=$((file_count - keep_count))
    if ((delete_count > 0)); then
        local files_to_delete
        files_to_delete=$(printf '%s\n' "$sorted_files" | head -n "$delete_count")
        while IFS= read -r file; do
            if [[ -n "$file" && -f "$file" ]]; then
                rm -f "$file"
            fi
        done <<< "$files_to_delete"
    fi
}

cleanup_old_logs "$LOG_DIR"

TIMESTAMP="$(date +%Y%m%d-%H%M%S)"
LOG_FILE="$LOG_DIR/full-build-${TIMESTAMP}.log"
LOG_FILE_FOR_DISPLAY="$LOG_FILE"
if [[ "$RUNNING_IN_MINGW" == "true" ]]; then
    LOG_FILE_FOR_DISPLAY="$(to_host_path "$LOG_FILE")"
fi
: >"$LOG_FILE"
SCRIPT_START_TIME="$(date +%s)"

BUILD_TIMEOUT_SECONDS="${QUIET_BUILD_TIMEOUT_SECONDS:-180}"
if ! [[ "$BUILD_TIMEOUT_SECONDS" =~ ^[0-9]+$ ]]; then
    BUILD_TIMEOUT_SECONDS=180
fi
BUILD_STALL_SECONDS="${QUIET_BUILD_STALL_SECONDS:-$BUILD_TIMEOUT_SECONDS}"
if ! [[ "$BUILD_STALL_SECONDS" =~ ^[0-9]+$ ]] || ((BUILD_STALL_SECONDS <= 0)); then
    BUILD_STALL_SECONDS="$BUILD_TIMEOUT_SECONDS"
fi
# Absolute cap that applies even while output keeps progressing: a build that
# prints continuously (for example a looping test) must still end.
BUILD_MAX_SECONDS="${QUIET_BUILD_MAX_SECONDS:-5400}"
if ! [[ "$BUILD_MAX_SECONDS" =~ ^[0-9]+$ ]] || ((BUILD_MAX_SECONDS <= 0)); then
    BUILD_MAX_SECONDS=5400
fi
if ((BUILD_MAX_SECONDS < BUILD_TIMEOUT_SECONDS)); then
    BUILD_MAX_SECONDS="$BUILD_TIMEOUT_SECONDS"
fi
BUILD_HEARTBEAT_SECONDS="${QUIET_BUILD_HEARTBEAT_SECONDS:-60}"
if ! [[ "$BUILD_HEARTBEAT_SECONDS" =~ ^[0-9]+$ ]] || ((BUILD_HEARTBEAT_SECONDS <= 0)); then
    BUILD_HEARTBEAT_SECONDS=60
fi

MAVEN_FLAGS=(
    -B
    -ntp
    -Dstyle.color=never
    -Dorg.slf4j.simpleLogger.log.org.apache.maven.cli.transfer.Slf4jMavenTransferListener=WARN
)

format_elapsed() {
    local total_seconds="$1"
    local hours=$((total_seconds / 3600))
    local minutes=$(((total_seconds % 3600) / 60))
    local seconds=$((total_seconds % 60))
    if ((hours > 0)); then
        printf '%dh%02dm%02ds' "$hours" "$minutes" "$seconds"
    elif ((minutes > 0)); then
        printf '%dm%02ds' "$minutes" "$seconds"
    else
        printf '%ds' "$seconds"
    fi
}

print_warn_or_above_lines() {
    local file="$1"
    awk '
        /\[(WARNING|WARN|ERROR)\]/ ||
        /(^|[[:space:]])(WARN|WARNING|ERROR|FATAL)([[:space:]:]|$)/ ||
        /^\[FAIL\]/ {
            print
        }
    ' "$file"
}

is_warn_or_above_text() {
    local line="$1"
    [[ "$line" =~ \[(WARNING|WARN|ERROR)\] ||
        "$line" =~ (^|[[:space:]])(WARN|WARNING|ERROR|FATAL)([[:space:]:]|$) ||
        "$line" == "[FAIL]"* ]]
}

usage() {
    cat <<'EOF'
Usage: scripts/run-full-build-quiet.sh [--validate-only] [--preflight-only] [--goals "goal..."] [--] [maven-args...]

The default local invocation repairs license headers and formatting before it
runs the Maven verify gate. Script/action checks run separately with
scripts/run-script-checks.sh and are required only for script/workflow changes. Hosted CI uses
--validate-only to validate the same gate without modifying its checkout.
Maven output is filtered and the complete log is written to .agents/logs/full-build-*.log.
The --preflight-only compatibility alias runs only the standalone script suite.
The Bash watchdog keeps the default 180-second timeout as the earliest timeout
point, then allows a build that keeps emitting Maven output to continue until no
output progresses for QUIET_BUILD_STALL_SECONDS, which defaults to the timeout.
QUIET_BUILD_MAX_SECONDS (default 5400) ends the build even while output keeps
progressing, so continuous output cannot keep it running forever.
QUIET_BUILD_HEARTBEAT_SECONDS controls periodic still-running watchdog output.

Examples:
  scripts/run-full-build-quiet.sh
  scripts/run-full-build-quiet.sh --validate-only
  scripts/run-full-build-quiet.sh --preflight-only
  scripts/run-full-build-quiet.sh -- -pl ta4j-core
  scripts/run-full-build-quiet.sh --goals "test jacoco:report jacoco:check" -- -pl ta4j-core -am
  scripts/run-full-build-quiet.sh --goals test -- -Dgroups=integration -Dta4j.excludedTestTags=analysis-demo,benchmark,requires-cuda,requires-metal,requires-opencl,requires-display,requires-headless
EOF
}


GOALS=(clean license:format spotless:apply verify)
EXTRA_MAVEN_ARGS=()
DEFAULT_GATE="true"
PREFLIGHT_ONLY="false"
VALIDATE_ONLY="false"
while (($# > 0)); do
    case "$1" in
        -h|--help)
            usage
            exit 0
            ;;
        --goals)
            shift
            if (($# == 0)) || [[ -z "$1" ]]; then
                echo "Missing value for --goals" >&2
                exit 2
            fi
            read -r -a GOALS <<< "$1"
            DEFAULT_GATE="false"
            shift
            ;;
        --goals=*)
            goal_value="${1#--goals=}"
            if [[ -z "$goal_value" ]]; then
                echo "Missing value for --goals" >&2
                exit 2
            fi
            read -r -a GOALS <<< "$goal_value"
            DEFAULT_GATE="false"
            shift
            ;;
        --preflight-only)
            PREFLIGHT_ONLY="true"
            shift
            ;;
        --validate-only)
            VALIDATE_ONLY="true"
            shift
            ;;
        --)
            shift
            EXTRA_MAVEN_ARGS+=("$@")
            break
            ;;
        *)
            EXTRA_MAVEN_ARGS+=("$1")
            shift
            ;;
    esac
done
if [[ "$VALIDATE_ONLY" == "true" && "$DEFAULT_GATE" != "true" ]]; then
    echo "--validate-only cannot be combined with --goals" >&2
    exit 2
fi

if [[ "$VALIDATE_ONLY" == "true" ]]; then
    GOALS=(clean license:check spotless:check verify)
fi
if [[ "$PREFLIGHT_ONLY" == "true" ]]; then
    # Compatibility alias; ordinary Maven builds never run script/action checks.
    exec bash "$REPO_ROOT/scripts/run-script-checks.sh"
fi

if [[ "$DEFAULT_GATE" == "true" ]]; then
    DEFAULT_MAVEN_ARGS=("-Dta4j.excludedTestTags=analysis-demo,benchmark,requires-cuda,requires-metal,requires-opencl,requires-display,requires-headless")
    if ((${#EXTRA_MAVEN_ARGS[@]} > 0)); then
        DEFAULT_MAVEN_ARGS+=("${EXTRA_MAVEN_ARGS[@]}")
    fi
    EXTRA_MAVEN_ARGS=("${DEFAULT_MAVEN_ARGS[@]}")
fi

if ((${#GOALS[@]} == 0)); then
    echo "At least one Maven goal is required" >&2
    exit 2
fi

MAVEN_CMD_PREFIX=(mvn)
if [[ -x "./mvnw" ]]; then
    MAVEN_CMD_PREFIX=("./mvnw")
elif [[ -f "./mvnw" ]]; then
    MAVEN_CMD_PREFIX=(sh "./mvnw")
fi

MVN_CMD=("${MAVEN_CMD_PREFIX[@]}" "${MAVEN_FLAGS[@]}")
if ((${#EXTRA_MAVEN_ARGS[@]} > 0)); then
    MVN_CMD+=("${EXTRA_MAVEN_ARGS[@]}")
fi
MVN_CMD+=("${GOALS[@]}")

{
    printf 'Command:'
    printf ' %q' "${MVN_CMD[@]}"
    printf '\n'
} >>"$LOG_FILE"

watchdog_epoch() {
    local test_clock_file="$1"
    if [[ -n "$test_clock_file" ]]; then
        cat "$test_clock_file"
    else
        date +%s
    fi
}

run_with_timeout() {
    local timeout_marker_file="$1"
    local timeout_seconds="$2"
    local progress_file="$3"
    local stall_seconds="$4"
    local heartbeat_seconds="$5"
    shift 5
    local test_clock_file="${QUIET_BUILD_TEST_CLOCK_FILE:-}"
    local watchdog_poll_seconds=1
    if [[ -n "$test_clock_file" ]]; then
        watchdog_poll_seconds="${QUIET_BUILD_TEST_WATCHDOG_POLL_SECONDS:-1}"
    fi
    : >"$timeout_marker_file"

    # Capture the initial clock before launching so the timeout counts from build
    # start rather than the watcher's first poll. A fast fake Maven that advances
    # the test clock to completion before the watcher first polls would otherwise
    # freeze elapsed at zero and never exercise the timeout boundary.
    local start_epoch
    start_epoch="$(watchdog_epoch "$test_clock_file")"

    "$@" &
    local command_pid=$!

    (
        local elapsed=0
        local sleep_pid=""
        local now_epoch
        local last_progress_epoch
        local last_heartbeat_epoch
        local last_progress_size=0
        last_progress_epoch="$start_epoch"
        last_heartbeat_epoch="$start_epoch"
        if [[ -f "$progress_file" ]]; then
            last_progress_size="$(wc -c <"$progress_file" | tr -d '[:space:]')"
            if ! [[ "$last_progress_size" =~ ^[0-9]+$ ]]; then
                last_progress_size=0
            fi
            if ((last_progress_size > 0)); then
                last_progress_epoch="$(watchdog_epoch "$test_clock_file")"
            fi
        fi
        trap 'if [[ -n "${sleep_pid:-}" ]]; then kill "$sleep_pid" >/dev/null 2>&1 || true; fi; exit 0' TERM INT
        while true; do
            sleep "$watchdog_poll_seconds" &
            sleep_pid="$!"
            wait "$sleep_pid" >/dev/null 2>&1 || exit 0
            sleep_pid=""
            if ! kill -0 "$command_pid" >/dev/null 2>&1; then
                exit 0
            fi
            now_epoch="$(watchdog_epoch "$test_clock_file")"
            elapsed=$((now_epoch - start_epoch))

            if [[ -f "$progress_file" ]]; then
                local progress_size
                progress_size="$(wc -c <"$progress_file" | tr -d '[:space:]')"
                if [[ "$progress_size" =~ ^[0-9]+$ ]] && ((progress_size > last_progress_size)); then
                    last_progress_size="$progress_size"
                    last_progress_epoch="$now_epoch"
                fi
            fi

            local idle_seconds=$((now_epoch - last_progress_epoch))
            if ((now_epoch - last_heartbeat_epoch >= heartbeat_seconds)); then
                local heartbeat_line
                heartbeat_line="$(printf '[WARN] quiet build still running after %s (timeout %ss; no-output stall limit %ss)' \
                    "$(format_elapsed "$elapsed")" "$timeout_seconds" "$stall_seconds")"
                printf '%s\n' "$heartbeat_line" >&"$QUIET_BUILD_STDOUT_FD"
                printf '%s\n' "$heartbeat_line" >>"$LOG_FILE"
                last_heartbeat_epoch="$now_epoch"
            fi
            if ((elapsed >= BUILD_MAX_SECONDS)); then
                printf 'maximum elapsed=%s max=%s\n' "$elapsed" "$BUILD_MAX_SECONDS" >"$timeout_marker_file"
                kill -TERM "$command_pid" >/dev/null 2>&1 || true
                sleep 5
                if kill -0 "$command_pid" >/dev/null 2>&1; then
                    kill -KILL "$command_pid" >/dev/null 2>&1 || true
                fi
                exit 0
            fi
            if ((elapsed >= timeout_seconds && idle_seconds >= stall_seconds)); then
                printf 'elapsed=%s idle=%s stall=%s timeout=%s\n' \
                    "$elapsed" "$idle_seconds" "$stall_seconds" "$timeout_seconds" >"$timeout_marker_file"
                kill -TERM "$command_pid" >/dev/null 2>&1 || true
                sleep 5
                if kill -0 "$command_pid" >/dev/null 2>&1; then
                    kill -KILL "$command_pid" >/dev/null 2>&1 || true
                fi
                exit 0
            fi
        done
    ) &
    local timeout_watcher_pid=$!

    set +e
    wait "$command_pid"
    local command_status=$?
    set -e

    if kill -0 "$timeout_watcher_pid" >/dev/null 2>&1; then
        kill "$timeout_watcher_pid" >/dev/null 2>&1 || true
    fi
    wait "$timeout_watcher_pid" >/dev/null 2>&1 || true

    if [[ -s "$timeout_marker_file" ]]; then
        return 124
    fi
    return "$command_status"
}

run_maven_build() {
    if ((BUILD_TIMEOUT_SECONDS > 0)); then
        run_with_timeout "$TIMEOUT_MARKER_FILE" "$BUILD_TIMEOUT_SECONDS" "$RAW_OUTPUT_FILE" "$BUILD_STALL_SECONDS" "$BUILD_HEARTBEAT_SECONDS" "${MVN_CMD[@]}"
        return $?
    fi
    "${MVN_CMD[@]}"
}

extract_test_summary() {
    local total_run=0
    local total_failures=0
    local total_errors=0
    local total_skipped=0
    local has_aggregated="false"
    local fallback_summary=""
    local line
    while IFS= read -r line || [[ -n "$line" ]]; do
        if [[ "$line" =~ ^\[(INFO|WARNING)\][[:space:]]+Tests\ run:\ ([0-9]+),\ Failures:\ ([0-9]+),\ Errors:\ ([0-9]+),\ Skipped:\ ([0-9]+)[[:space:]]*$ ]]; then
            has_aggregated="true"
            total_run=$((total_run + BASH_REMATCH[2]))
            total_failures=$((total_failures + BASH_REMATCH[3]))
            total_errors=$((total_errors + BASH_REMATCH[4]))
            total_skipped=$((total_skipped + BASH_REMATCH[5]))
        elif [[ "$line" =~ Tests\ run:\ ([0-9]+),\ Failures:\ ([0-9]+),\ Errors:\ ([0-9]+),\ Skipped:\ ([0-9]+) ]]; then
            fallback_summary="Tests run: ${BASH_REMATCH[1]}, Failures: ${BASH_REMATCH[2]}, Errors: ${BASH_REMATCH[3]}, Skipped: ${BASH_REMATCH[4]}"
        fi
    done <"$LOG_FILE"

    if [[ "$has_aggregated" == "true" ]]; then
        printf 'Tests run: %d, Failures: %d, Errors: %d, Skipped: %d' "$total_run" "$total_failures" "$total_errors" "$total_skipped"
        return 0
    fi
    if [[ -n "$fallback_summary" ]]; then
        printf '%s' "$fallback_summary"
    fi
}

print_jacoco_coverage() {
    local -a coverage_reports=()
    local report
    for report in "$REPO_ROOT"/*/target/site/jacoco/jacoco.csv; do
        if [[ -f "$report" ]]; then
            coverage_reports+=("$report")
        fi
    done

    if ((${#coverage_reports[@]} == 0)); then
        return 0
    fi

    for report in "${coverage_reports[@]}"; do
        awk -F, '
            function pct(covered, missed, total) {
                total = covered + missed
                if (total == 0) {
                    return "n/a"
                }
                return sprintf("%.2f%%", (covered * 100) / total)
            }
            NR == 2 {
                group = $1
            }
            NR > 1 {
                instruction_missed += $4
                instruction_covered += $5
                branch_missed += $6
                branch_covered += $7
                line_missed += $8
                line_covered += $9
            }
            END {
                if (group != "") {
                    printf "JaCoCo: %s line %s, branch %s, instruction %s\n",
                        group,
                        pct(line_covered, line_missed),
                        pct(branch_covered, branch_missed),
                        pct(instruction_covered, instruction_missed)
                }
            }
        ' "$report"
    done
}

print_spotbugs_findings() {
    command -v python3 >/dev/null 2>&1 || return 0
    local report
    while IFS= read -r report; do
        python3 - "$report" <<'PY' || true
import sys
import xml.etree.ElementTree as ET

report = sys.argv[1]
for bug in ET.parse(report).getroot().iter("BugInstance"):
    line = bug.find("SourceLine")
    where = ""
    if line is not None:
        where = f" at {line.get('sourcepath')}:{line.get('start')}"
    message = bug.findtext("LongMessage") or bug.get("type")
    print(f"[ERROR] SpotBugs {bug.get('type')} (priority {bug.get('priority')}){where}: {message}")
PY
    done < <(find . -path ./.agents -prune -o -path '*/target/spotbugsXml.xml' -newer "$BUILD_START_MARKER" -print 2>/dev/null)
}

print_final_summary() {
    local status="$1"
    local elapsed
    elapsed="$(format_elapsed "$(($(date +%s) - SCRIPT_START_TIME))")"
    echo "Build: $status in $elapsed"

    local summary
    summary="$(extract_test_summary)"
    if [[ -n "$summary" ]]; then
        echo "$summary"
    fi

    print_jacoco_coverage
    echo "Log: $LOG_FILE_FOR_DISPLAY"
}

RAW_OUTPUT_FILE="$(mktemp "${TMPDIR:-/tmp}/ta4j-quiet-build-output.XXXXXX")"
TMP_FILES+=("$RAW_OUTPUT_FILE")
BUILD_START_MARKER="$(mktemp "${TMPDIR:-/tmp}/ta4j-quiet-build-start.XXXXXX")"
TMP_FILES+=("$BUILD_START_MARKER")

TIMEOUT_MARKER_FILE=""
if ((BUILD_TIMEOUT_SECONDS > 0)); then
    TIMEOUT_MARKER_FILE="$(mktemp "${TMPDIR:-/tmp}/ta4j-quiet-build-timeout-marker.XXXXXX")"
    TMP_FILES+=("$TIMEOUT_MARKER_FILE")
fi

set +o pipefail
set +e
run_maven_build >"$RAW_OUTPUT_FILE" 2>&1 &
build_runner_pid=$!

wait "$build_runner_pid"
mvn_status=$?

while IFS= read -r line || [[ -n "$line" ]]; do
    printf '%s\n' "$line" >>"$LOG_FILE"
    if is_warn_or_above_text "$line"; then
        printf '%s\n' "$line"
    fi
done <"$RAW_OUTPUT_FILE"
filter_status=$?

set -e
set -o pipefail

if ((mvn_status != 0 || filter_status != 0)); then
    if ((mvn_status == 124)); then
        timeout_detail="$(cat "$TIMEOUT_MARKER_FILE" 2>/dev/null || true)"
        if [[ "$timeout_detail" =~ ^maximum[[:space:]]+elapsed=([0-9]+)[[:space:]]+max=([0-9]+)$ ]]; then
            echo "Build: timed out after ${BASH_REMATCH[1]}s (maximum build time ${BASH_REMATCH[2]}s reached while output was still progressing) in $(format_elapsed "$(($(date +%s) - SCRIPT_START_TIME))")"
        elif [[ "$timeout_detail" =~ ^elapsed=([0-9]+)[[:space:]]+idle=([0-9]+)[[:space:]]+stall=([0-9]+)[[:space:]]+timeout=([0-9]+)$ ]]; then
            echo "Build: timed out after ${BASH_REMATCH[1]}s (timeout ${BASH_REMATCH[4]}s; no output progress for ${BASH_REMATCH[2]}s, stall limit ${BASH_REMATCH[3]}s) in $(format_elapsed "$(($(date +%s) - SCRIPT_START_TIME))")"
        else
            echo "Build: timed out after ${BUILD_TIMEOUT_SECONDS}s in $(format_elapsed "$(($(date +%s) - SCRIPT_START_TIME))")"
        fi
        echo "Log: $LOG_FILE_FOR_DISPLAY"
        exit 124
    fi
    print_spotbugs_findings
    print_final_summary "failed"
    if ((mvn_status != 0)); then
        exit "$mvn_status"
    fi
    exit 1
fi

print_final_summary "success"
