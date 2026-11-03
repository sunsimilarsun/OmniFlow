#!/usr/bin/env bash
# Pure Kotlin policy/batching checks. Does not replace Gradle or device tests.
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
src=apps/search/app/src/main/java/dev/omniflow/omniflow
test=apps/search/app/src/test/java/dev/omniflow/omniflow
kotlinc "$src/SearchCompactPolicy.kt" "$src/SearchResultScope.kt" \
  "$src/SearchPerformancePolicy.kt" "$src/SearchFrameBatcher.kt" \
  "$test/SearchCompactChecks.kt" tools/kotlin/SearchCompactSmoke.kt \
  -include-runtime -d "$out/checks.jar"
java -jar "$out/checks.jar"
