#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -m unittest tools.test_search_static_shortcuts tools.test_search_v023_access -v
jar="$(mktemp -t search-static-checks-XXXXXX.jar)"
trap 'rm -f "$jar"' EXIT
src=apps/search/app/src/main/java/dev/omniflow/omniflow
kotlinc "$src/StaticShortcutPolicy.kt" "$src/StaticShortcutXml.kt" "$src/SearchAccessPolicy.kt" \
  tools/kotlin/search/StaticShortcutChecks.kt -include-runtime -d "$jar"
java -jar "$jar" tools/fixtures/static_shortcuts
