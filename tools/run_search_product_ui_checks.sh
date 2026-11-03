#!/usr/bin/env bash
# Offline source checks and Android-free production policy execution. Not an APK build.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -m unittest \
 tools.test_search_product_ui \
 tools.test_search_v023_access \
 tools.test_search_independent_boundary.IndependentSearchBoundaryTest.test_manifest_only_exposes_search_user_entrypoints \
 tools.test_search_v022_integration.SearchUnifiedIntegrationTest.test_public_protocol_and_minimal_manifest \
 tools.test_search_v0227_demo_parity.SearchV0227DemoParityTest.test_search_has_demo_style_helper_and_local_result_filter_chips \
 tools.test_search_v0227_demo_parity.SearchV0227DemoParityTest.test_scope_filters_existing_results_not_provider_permissions \
 tools.test_search_v0227_demo_parity.SearchV0227DemoParityTest.test_catalog_filter_is_visual_not_a_new_discovery_protocol -v
src=apps/search/app/src/main/java/dev/omniflow/omniflow
scratch="$(mktemp -d -t omniflow-product-ui-XXXXXX)"
trap 'rm -rf "$scratch"' EXIT
kotlinc "$src/SearchProductPolicy.kt" "$src/SearchResultScope.kt" "$src/SearchSourcePolicy.kt" \
 tools/kotlin/search/SearchProductUiChecks.kt -include-runtime -d "$scratch/product.jar"
java -jar "$scratch/product.jar"
kotlinc "$src/StaticShortcutPolicy.kt" "$src/StaticShortcutXml.kt" "$src/SearchAccessPolicy.kt" \
 tools/kotlin/search/StaticShortcutChecks.kt -include-runtime -d "$scratch/static.jar"
java -jar "$scratch/static.jar" tools/fixtures/static_shortcuts
