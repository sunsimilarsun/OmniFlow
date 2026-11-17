#!/usr/bin/env python3
"""Search v0.22.7 visual/interaction parity source checks.

These checks inspect Android Kotlin source and Manifest. They do not render
a screenshot or substitute for the Windows Gradle build / on-device UI review.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "apps/search/app/src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchV0227DemoParityTest(unittest.TestCase):
    def source(self, filename):
        return (SRC / filename).read_text(encoding="utf-8")

    def test_search_has_compact_line_tabs_without_helper_row(self):
        panel = self.source("FloatingSearchPanel.kt")
        self.assertNotIn("本机优先", panel)
        self.assertNotIn("范围与权限", panel)
        self.assertNotIn("private val helper", panel)
        self.assertIn("SearchLineTabs(context, SearchResultScope.choices)", panel)
        self.assertIn("minimumHeight = dp(48)", panel)
        self.assertIn("fun resultHeading(", panel)
        self.assertIn('OmniGlyph("more", style.sub)', panel)
        self.assertNotIn("private val sourceName", panel)
        self.assertIn("默认搜索方式", panel)
        self.assertIn('SearchGlassMenu.Item("权限与能力"', self.source("SearchMainActivity.kt"))

    def test_scope_filters_existing_results_not_provider_permissions(self):
        scope = self.source("SearchResultScope.kt")
        main = self.source("SearchMainActivity.kt")
        for kind in ("ALL", "APP", "SHORTCUT", "CONTACT", "CALENDAR", "SETTING"):
            self.assertIn("const val " + kind, scope)
        for kind in ("picked_shortcut", "configured_shortcut", "calculator"):
            self.assertIn('"' + kind + '"', scope)
        self.assertIn("private var resultScope = SearchResultScope.ALL", main)
        self.assertIn("lastPresented = PresentedResult(", main)
        self.assertIn("SearchResultScope.accepts(resultScope, it.kind)", main)
        self.assertIn("panel.setResultScope(resultScope", main)
        self.assertIn('panel.resultHeadingView("本机结果", heading)', main)
        self.assertIn("panel.reconcileResultCards(resultPrefix,", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("selected = false", main)

    def test_source_manager_uses_three_summary_metrics_and_horizontal_chips(self):
        settings = self.source("SearchSettingsActivity.kt")
        for text in ("统一入口列表", "网页搜索", "应用内搜索", "快捷入口"):
            self.assertIn(text, settings)
        self.assertIn("private fun showSourceSummary(", settings)
        self.assertIn("refreshSourceSummary()", settings)
        self.assertIn("sourceSummaryNumbers", settings)
        self.assertIn("sourceFilterButtons", settings)
        self.assertIn("HorizontalScrollView(this)", settings)
        self.assertIn("sourceCategory = position", settings)
        self.assertIn("SearchSourcePagePolicy.count(sourceVisibleLimit, total)", settings)
        self.assertIn("SearchRuleEditPolicy.reconcile(", settings)
        self.assertIn("compactSourceRow(", settings)

    def test_catalog_filter_is_visual_not_a_new_discovery_protocol(self):
        catalog = self.source("SearchCatalogActivity.kt")
        self.assertIn("private var originFilter", catalog)
        self.assertIn("private fun renderFilters()", catalog)
        self.assertNotIn("private lateinit var category: Spinner", catalog)
        self.assertIn("return when (categoryIndex)", catalog)
        self.assertIn("SearchEntryCatalog.discover(applicationContext, rules, cancellation)", catalog)
        self.assertIn("SearchAccessPolicy.page(filtered, page)", catalog)

    def test_main_menu_is_bottom_sheet_but_has_safe_platform_fallback(self):
        menu = self.source("SearchGlassMenu.kt")
        main = self.source("SearchMainActivity.kt")
        self.assertIn("class Item(", menu)
        self.assertIn("Dialog(activity)", menu)
        self.assertIn("setGravity(Gravity.BOTTOM)", menu)
        self.assertNotIn("setBlurBehindRadius(", menu)
        self.assertIn("SearchGlassMenu.show(this", main)
        self.assertIn('Log.e("OmniFlowSearch", "Glass menu fallback"', main)
        self.assertIn("AlertDialog.Builder(this).setTitle", main)
        self.assertIn("openSettings()", main)

    def test_safe_window_and_permissions_are_not_changed(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        activities = {
            item.get(ANDROID + "name"): item.get(ANDROID + "theme")
            for item in manifest.findall("./application/activity")
        }
        self.assertEqual(activities["dev.omniflow.omniflow.SearchMainActivity"],
                         "@style/SearchTransparentWindow")
        for name in ("SearchSettingsActivity", "SearchCatalogActivity", "SearchProductActivity", "SearchAccessActivity"):
            self.assertEqual(activities["dev.omniflow.omniflow." + name],
                             "@style/Theme.OmniFlowSearch.SafePage")
        perms = {item.get(ANDROID + "name") for item in manifest.findall("uses-permission")}
        self.assertEqual(perms, {"android.permission.READ_CONTACTS",
                                 "android.permission.READ_CALENDAR", "android.permission.CAMERA"})
        self.assertNotIn("setBlurBehindRadius(",
                         self.source("SearchGlassPageWindow.kt"))

    def test_version_and_unit_test_are_new_candidate_not_old_release(self):
        gradle = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), 14)
        self.assertRegex(gradle, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')
        unit = (ROOT / "apps/search/app/src/test/java/dev/omniflow/omniflow/"
                "SearchResultScopeTest.kt").read_text(encoding="utf-8")
        self.assertIn("class SearchResultScopeTest", unit)
        self.assertIn("filtersOnlyAlreadyRetrievedLocalResultKinds", unit)


if __name__ == "__main__":
    unittest.main()
