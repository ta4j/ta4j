#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

./mvnw -B -DskipTests -Dgpg.skip=true -Pproduction-release -pl .,ta4j-core compile javadoc:javadoc 2>&1 | tee "$log"
bash scripts/release/release_helpers.sh javadoc-warnings \
  --baseline scripts/release/javadoc-warning-baseline.txt \
  --output "${JAVADOC_PREFLIGHT_REPORT:-/dev/null}" \
  --fail-on-new \
  "$log"
