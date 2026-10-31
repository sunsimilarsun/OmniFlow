#!/usr/bin/env python3
"""U2 source and contract guards; not a substitute for Android/JVM testing."""

from pathlib import Path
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
        self.assertIn("const val MAX_SOURCES = 264", paging)
        self.assertIn("SearchSourcePagePolicy.count(sourceVisibleLimit, total)", settings)
        self.assertIn("SearchSourcePagePolicy.next(sourceVisibleLimit, total)", settings)
        self.assertIn("SearchSourcePagePolicy.count(visibleLimit, filtered.size,", catalog)
        self.assertIn("SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES", catalog)
        self.assertIn("SearchSourcePagePolicy.next(visibleLimit, filtered.size,", catalog)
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
        for field in ("FILTER_QUERY", "FILTER_CATEGORY", "FILTER_LIMIT"):
            self.assertIn("outState.put", catalog)
            self.assertIn(field, catalog)
        self.assertIn("InputFilter.LengthFilter(120)", catalog)
        self.assertIn("ui.postDelayed(job, 140L)", catalog)
        self.assertIn("pendingFilter?.let(ui::removeCallbacks)", catalog)

    def test_stable_safe_window_and_direct_search_unchanged(self):
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        pages = {x.get(ANDROID + "name"): x for x in
                 root.findall("./application/activity")}
        self.assertEqual(len(pages), 3)
        for name in ("SearchSettingsActivity", "SearchCatalogActivity"):
            self.assertEqual(pages["dev.omniflow.omniflow." + name].get(
                ANDROID + "theme"), "@style/Theme.OmniFlowSearch.SafePage")
        main = self.source("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("NativeLocalSearch.search(", main)
        perms = {x.get(ANDROID + "name") for x in root.findall("uses-permission")}
        self.assertEqual(perms, {"android.permission.READ_CONTACTS",
                                 "android.permission.READ_CALENDAR"})

    def test_unit_tests_added_and_incremental_version(self):
        junit_dir = APP / "src/test/java/dev/omniflow/omniflow"
        self.assertIn("class SearchRuleEditPolicyTest",
                      (junit_dir / "SearchRuleEditPolicyTest.kt").read_text(encoding="utf-8"))
        self.assertIn("class SearchSourcePagePolicyTest",
                      (junit_dir / "SearchSourcePagePolicyTest.kt").read_text(encoding="utf-8"))
        build = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("versionCode = 16", build)
        self.assertIn('versionName = "0.22.11-dev"', build)


if __name__ == "__main__":
    unittest.main()
