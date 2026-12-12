#!/usr/bin/env python3
"""U2 source and contract guards; not a substitute for Android/JVM testing."""

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app"
SRC = APP / "src/main/java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchU2AtomicPagingTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_atomic_store_update_and_conflict_policy(self):
        settings = self.source("SearchSettingsActivity.kt")
        store = self.source("NativeRouteStore.kt")
        policy = self.source("SearchRuleEditPolicy.kt")
        self.assertIn("NativeRouteStore.update(applicationContext)", settings)
        self.assertIn("SearchRuleEditPolicy.reconcile(observed, updated, latest, operation)", settings)
        self.assertIn("@Synchronized fun update(context: Context", store)
        self.assertNotIn("NativeRouteStore.save(applicationContext, updated)", settings)
        self.assertIn("currentById[id] != before[id]", policy)
        self.assertIn("requestedIds == observedIds", policy)
        self.assertIn("if (latest == observed) return requested", policy)
        self.assertIn("stale reorder", policy.lower())

    def test_bounded_sources_and_catalog_pagination(self):
        settings = self.source("SearchSettingsActivity.kt")
        catalog = self.source("SearchCatalogActivity.kt")
        paging = self.source("SearchSourcePagePolicy.kt")
        self.assertIn("const val CHUNK_SIZE = 24", paging)
        self.assertIn("const val MAX_SOURCES = SearchRuleLimits.COUNT + 64", paging)
        self.assertIn("SearchSourcePagePolicy.count(sourceVisibleLimit, total)", settings)
        self.assertIn("SearchSourcePagePolicy.next(sourceVisibleLimit, total)", settings)
        self.assertIn("val window = SearchAccessPolicy.page(filtered, page)", catalog)
        self.assertIn("rows.submit(window.items,", catalog)
        self.assertIn("nextPage.isEnabled = page + 1 < window.pages", catalog)
        self.assertIn("previousPage.isEnabled = page > 0", catalog)
        self.assertNotIn("filtered.take(80)", catalog)
        self.assertIn("matches.take(visibleCount)", settings)
        self.assertIn("matchingShortcuts.take(shortcutSlots)", settings)

    def test_settings_filter_focus_survives_rule_reload(self):
        s = self.source("SearchSettingsActivity.kt")
        self.assertIn("if (sourceRows != null) renderSourceRows()", s)
        self.assertIn("val preserveList = sourceRows != null && prefs == p", s)
        self.assertIn("sourceTitle?.text", s)
        self.assertIn("prefs.copy(defaultRuleId = updated.defaultRuleId) == updated", s)
        self.assertIn("if (defaultOnly) renderSourceRows() else render()", s)
        self.assertIn("sourceVisibleLimit = SearchSourcePagePolicy.CHUNK_SIZE", s)
        self.assertIn("outState.putInt(SOURCE_VISIBLE_LIMIT, sourceVisibleLimit)", s)
        self.assertIn("sourceRows = null", s)
        self.assertIn("private fun renderMinimalRecovery(", s)
        self.assertIn("private fun drawSourceRows()", s)
        self.assertIn('Log.e("OmniFlowSearch", "SearchSettings list render failed"', s)
        self.assertIn("复制现有来源规则备份", s)

    def test_catalog_query_page_state_restores_without_scanning_again(self):
        catalog = self.source("SearchCatalogActivity.kt")
        for key, value_type in (("catalog_query", "String"), ("catalog_group", "String"),
                                ("${id}_category", "Int"), ("${id}_origin", "String"),
                                ("${id}_page", "Int"), ("${id}_scroll", "Int")):
            self.assertIn(f'outState.put{value_type}("{key}"', catalog)
            self.assertIn(f'state?.get{value_type}("{key}"', catalog)
        self.assertIn('state?.getString("catalog_query") ?: intent.getStringExtra("catalog_query")', catalog)
        self.assertIn('query = style.input("搜索应用或功能，例如：支付宝扫码", initialQuery, 200)', catalog)
        self.assertIn("InputFilter.LengthFilter(limit)", self.source("SearchProductStyle.kt"))
        switch = catalog.split("private fun selectGroup", 1)[1].split("private fun renderFilters", 1)[0]
        switch = re.sub(r"//[^\n]*", "", switch)
        self.assertIn("loadPanel()", switch)
        self.assertNotIn("fetch()", switch)

    def test_stable_safe_window_and_direct_search_unchanged(self):
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        pages = {x.get(ANDROID + "name"): x for x in
                 root.findall("./application/activity")}
        self.assertEqual({name.rsplit(".", 1)[-1] for name in pages}, {
            "SearchMainActivity", "SearchSettingsActivity", "SearchCatalogActivity",
            "SearchPageSetupActivity",
            "SearchProductActivity", "SearchAccessActivity", "SearchShortcutsActivity",
            "SearchPersonalActivity", "SearchBackupActivity", "SearchSettingsHubActivity",
            "SearchIconSettingsActivity", "SearchAppearanceEditorActivity",
            "SearchQuickActionsActivity", "SearchAdvancedActionsActivity", "SearchQrActivity", "SearchTextSelectionActivity"})
        for name in ("SearchSettingsActivity", "SearchCatalogActivity", "SearchProductActivity", "SearchAccessActivity", "SearchAppearanceEditorActivity"):
            self.assertEqual(pages["dev.omniflow.omniflow." + name].get(
                ANDROID + "theme"), "@style/Theme.OmniFlowSearch.SafePage")
        main = self.source("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("NativeLocalSearch.searchJoint(", main)
        perms = {x.get(ANDROID + "name") for x in root.findall("uses-permission")}
        self.assertEqual(perms, {"android.permission.READ_CONTACTS",
                                 "android.permission.READ_CALENDAR", "android.permission.CAMERA"})

    def test_unit_tests_added_and_incremental_version(self):
        junit_dir = APP / "src/test/java/dev/omniflow/omniflow"
        self.assertIn("class SearchRuleEditPolicyTest",
                      (junit_dir / "SearchRuleEditPolicyTest.kt").read_text(encoding="utf-8"))
        self.assertIn("class SearchSourcePagePolicyTest",
                      (junit_dir / "SearchSourcePagePolicyTest.kt").read_text(encoding="utf-8"))
        build = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", build).group(1)), 13)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == "__main__":
    unittest.main()
