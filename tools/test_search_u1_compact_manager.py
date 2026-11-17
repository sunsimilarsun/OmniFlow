#!/usr/bin/env python3
"""Search U1 compact source management contract guards (source-level only).

These checks are not a substitute for Android compilation or Activity UI tests.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "apps/search/app/src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchCompactSourceManagerTest(unittest.TestCase):
    def read(self, filename):
        return (SRC / filename).read_text(encoding="utf-8")

    def test_safe_activity_window_is_not_reintroduced_as_fullscreen_blur(self):
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        pages = {x.get(ANDROID + "name"): x.get(ANDROID + "theme")
                 for x in root.findall("./application/activity")}
        self.assertEqual(pages["dev.omniflow.omniflow.SearchMainActivity"],
                         "@style/SearchTransparentWindow")
        for page in ("SearchSettingsActivity", "SearchCatalogActivity"):
            self.assertEqual(pages["dev.omniflow.omniflow." + page],
                             "@style/Theme.OmniFlowSearch.SafePage")
        page_host = self.read("SearchGlassPageWindow.kt")
        self.assertNotIn("setBlurBehindRadius(", page_host)
        self.assertNotIn("addCrossWindowBlurEnabledListener", page_host)

    def test_compact_rows_and_accessible_more_actions(self):
        settings = self.read("SearchSettingsActivity.kt")
        self.assertIn("private fun compactSourceRow(", settings)
        self.assertIn("minimumHeight = dp(68)", settings)
        self.assertIn("ImageButton(this).apply", settings)
        self.assertIn('OmniGlyph("more", palette.secondary)', settings)
        self.assertIn("dp(48), dp(48)", settings)
        self.assertIn("contentDescription = \"更多操作：\" + title", settings)
        self.assertIn("private fun showRuleMenu(", settings)
        for option in ("设为默认搜索方式", "从搜索栏隐藏", "显示在搜索栏",
                       "上移", "下移", "编辑", "删除"):
            self.assertIn(option, settings)
        self.assertNotIn("fun actionRow(vararg actions", settings)

    def test_filter_is_ui_only_and_preserves_source_order(self):
        settings = self.read("SearchSettingsActivity.kt")
        policy = self.read("SearchSourceViewPolicy.kt")
        self.assertIn("rules.withIndex()", settings)
        self.assertIn("showRule(rule, index, list, effectiveDefault)", settings)
        self.assertIn("sourceQuery = next", settings)
        self.assertIn("ui.postDelayed(task, 120L)", settings)
        self.assertIn("pendingSourceFilter?.let(ui::removeCallbacks)", settings)
        self.assertIn("SearchSourceViewPolicy.visible(", settings)
        self.assertIn("Normalizer.Form.NFKC", policy)
        self.assertIn("query: String", policy)
        self.assertNotIn("NativeRouteStore.save(", policy)
        self.assertNotIn("SearchQueryParser", policy)

    def test_picked_shortcuts_and_sources_remain_in_one_manager(self):
        settings = self.read("SearchSettingsActivity.kt")
        self.assertIn("showRule(rule, index, list, effectiveDefault)", settings)
        self.assertIn("matchingShortcuts.take(shortcutSlots).forEach { showPickedShortcut(it, list) }", settings)
        self.assertIn("NativePickedShortcutStore.delete(applicationContext, entry.id, entry)", settings)
        self.assertIn("confirmPickedShortcutDeletion(entry)", settings)
        self.assertIn("private fun renderMinimalRecovery(", settings)
        self.assertIn("复制现有来源规则备份", settings)

    def test_existing_source_operations_and_data_paths_remain(self):
        settings = self.read("SearchSettingsActivity.kt")
        for symbol in ("private fun editRule(", "private fun moveRule(",
                       "private fun confirmDelete(", "private fun saveRules(",
                       "private fun updatePrefs(", "private fun showAppSearchEditor("):
            self.assertIn(symbol, settings)
        self.assertIn("NativeRouteStore.update(applicationContext)", settings)
        self.assertIn("NativeRouteStore.loadAll(applicationContext)", settings)
        self.assertIn("NativePickedShortcutStore.load(applicationContext)", settings)
        main = self.read("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)

    def test_version_and_permissions_are_unchanged_except_upgrade(self):
        build = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", build).group(1)), 13)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')
        self.assertIn('applicationId = "dev.omniflow.search"', build)
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        permissions = {x.get(ANDROID + "name") for x in root.findall("uses-permission")}
        self.assertEqual(permissions, {"android.permission.READ_CONTACTS",
                                       "android.permission.READ_CALENDAR", "android.permission.CAMERA"})


if __name__ == "__main__":
    unittest.main()
