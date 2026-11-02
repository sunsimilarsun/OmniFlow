#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -m unittest tools.test_search_product_ui tools.test_search_static_shortcuts \
  tools.test_search_independent_boundary.IndependentSearchBoundaryTest.test_manifest_only_exposes_search_user_entrypoints \
  tools.test_search_v022_integration.SearchUnifiedIntegrationTest.test_public_protocol_and_minimal_manifest -v
jar="$(mktemp -t search-product-checks-XXXXXX.jar)"
trap 'rm -f "$jar"' EXIT
src=apps/search/app/src/main/java/dev/omniflow/omniflow
kotlinc "$src/SearchProductPolicy.kt" "$src/SearchResultScope.kt" \
  tools/kotlin/search/SearchProductPolicyChecks.kt -include-runtime -d "$jar"
java -jar "$jar"
kotlinc "$src/StaticShortcutPolicy.kt" "$src/StaticShortcutXml.kt" "$src/SearchAccessPolicy.kt" \
  tools/kotlin/search/StaticShortcutChecks.kt -include-runtime -d "$jar"
java -jar "$jar" tools/fixtures/static_shortcuts
printf '%s\n' 'Offline checks only; Android Gradle/JUnit/Lint/APK and device acceptance are separate.'
