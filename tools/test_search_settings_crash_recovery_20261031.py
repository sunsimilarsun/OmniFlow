#!/usr/bin/env python3
"""Static regression guards for the Search settings instant-crash hotfix.

This does not prove that an installed APK launches on a specific Android ROM.
A real Activity start + logcat check remains mandatory before release.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app"
MAIN = APP / "src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchSourcesCrashRecoveryTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_main_menu_opens_internal_registered_settings(self):
        main = self.source("SearchMainActivity.kt")
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        pages = {entry.get(ANDROID + "name"): entry for entry in
                 root.findall("./application/activity")}
        self.assertIn('SearchSettingsNavigation.product(this, "sources")', main)
        product = self.source("SearchProductActivity.kt")
        self.assertIn("SearchSettingsNavigation.product(context, page)", product)
        navigation = self.source("SearchSettingsNavigation.kt")
        self.assertIn("Intent(context, SearchProductActivity::class.java)", navigation)
        self.assertIn('if (page == "permissions") { access(context); return }', navigation)
        self.assertIn("Intent(this, SearchSettingsActivity::class.java)", product)
        self.assertEqual(pages["dev.omniflow.omniflow.SearchProductActivity"].get(
            ANDROID + "exported"), "false")
        settings = pages["dev.omniflow.omniflow.SearchSettingsActivity"]
        self.assertEqual(settings.get(ANDROID + "exported"), "false")
        self.assertEqual(settings.get(ANDROID + "theme"),
                         "@style/Theme.OmniFlowSearch.SafePage")
        catalog = pages["dev.omniflow.omniflow.SearchCatalogActivity"]
        self.assertEqual(catalog.get(ANDROID + "theme"),
                         "@style/Theme.OmniFlowSearch.SafePage")
        self.assertEqual(pages["dev.omniflow.omniflow.SearchMainActivity"].get(
            ANDROID + "theme"), "@style/SearchTransparentWindow")

    def test_manager_theme_is_opaque_and_safe_on_black_wallpapers(self):
        tree = ET.parse(MAIN / "res/values/styles.xml").getroot()
        safe = tree.find("./style[@name='Theme.OmniFlowSearch.SafePage']")
        self.assertIsNotNone(safe)
        attrs = {x.get("name"): (x.text or "").strip() for x in safe.findall("item")}
        self.assertEqual(attrs["android:windowIsTranslucent"], "false")
        self.assertEqual(attrs["android:windowBackground"],
                         "@color/search_safe_page_background")
        self.assertEqual(attrs["android:backgroundDimEnabled"], "false")
        for folder in ("values", "values-night"):
            colors = ET.parse(MAIN / "res" / folder / "colors.xml").getroot()
            element = colors.find("./color[@name='search_safe_page_background']")
            self.assertIsNotNone(element)
            self.assertNotEqual((element.text or "").lower().strip(), "#000000")

    def test_child_pages_do_not_install_cross_window_blur(self):
        page = self.source("SearchGlassPageWindow.kt")
        self.assertIn("WindowManager.LayoutParams.FLAG_BLUR_BEHIND", page)
        self.assertIn("window.clearFlags(", page)
        self.assertNotIn("setBlurBehindRadius(", page)
        self.assertNotIn("addCrossWindowBlurEnabledListener", page)
        self.assertIn("ColorDrawable(surface)", page)
        self.assertIn("appearance.screen", page)
        self.assertIn("runCatching", page)
        self.assertIn('Log.e("OmniFlowSearch"', page)

    def test_source_editor_has_non_destructive_rendering_fallback(self):
        settings = self.source("SearchSettingsActivity.kt")
        self.assertIn("private fun renderMinimalRecovery(error: RuntimeException)", settings)
        self.assertIn("private fun renderFullPage()", settings)
        self.assertIn('Log.e("OmniFlowSearch", "SearchSettings render failed"', settings)
        self.assertIn("复制现有来源规则备份", settings)
        self.assertIn("重新加载来源管理", settings)
        self.assertIn("NativeRouteStore.loadAll(applicationContext)", settings)
        self.assertIn("NativePickedShortcutStore.load(applicationContext)", settings)
        self.assertIn("NativeRouteStore.update(applicationContext", settings)

    def test_search_shortcuts_and_permissions_are_unchanged(self):
        main = self.source("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("NativeLocalSearch.searchJoint(", main)
        tree = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        permissions = {x.get(ANDROID + "name") for x in tree.findall("uses-permission")}
        self.assertEqual(permissions, {"android.permission.READ_CONTACTS",
                                       "android.permission.READ_CALENDAR", "android.permission.CAMERA"})

    def test_version_is_upgradeable(self):
        gradle = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), 13)
        self.assertRegex(gradle, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')

if __name__ == "__main__":
    unittest.main()
