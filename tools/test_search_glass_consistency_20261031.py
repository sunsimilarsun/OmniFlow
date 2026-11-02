#!/usr/bin/env python3
"""Static Search glass-and-efficiency checks (not an Android rendering test)."""

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "apps/search/app/src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchVisualConsistencyTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_main_is_frosted_and_managers_use_safe_theme(self):
        tree = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        activities = tree.findall("./application/activity")
        self.assertEqual(len(activities), 5)
        names = {x.get(ANDROID + "name"): x for x in activities}
        self.assertEqual(names["dev.omniflow.omniflow.SearchMainActivity"].get(
            ANDROID + "theme"), "@style/SearchTransparentWindow")
        for name in ("SearchSettingsActivity", "SearchCatalogActivity"):
            self.assertEqual(names["dev.omniflow.omniflow." + name].get(
                ANDROID + "theme"), "@style/Theme.OmniFlowSearch.SafePage")
        self.assertEqual(sum(x.get(ANDROID + "exported") == "true"
                             for x in activities), 1)

    def test_page_glass_preserves_controls_but_disables_fullscreen_blur(self):
        page = self.source("SearchGlassPageWindow.kt")
        self.assertIn("FLAG_BLUR_BEHIND", page)
        self.assertIn("FLAG_DIM_BEHIND", page)
        self.assertIn("window.setBackgroundDrawable(ColorDrawable(surface))", page)
        self.assertIn("appearance.screen", page)
        self.assertNotIn("setBlurBehindRadius(", page)
        self.assertNotIn("addCrossWindowBlurEnabledListener", page)
        self.assertNotIn("removeCrossWindowBlurEnabledListener", page)
        self.assertIn("glassWindow.attach()", self.source("SearchSettingsActivity.kt"))
        self.assertIn("glassWindow.detach()", self.source("SearchSettingsActivity.kt"))
        self.assertIn("glassWindow.attach()", self.source("SearchCatalogActivity.kt"))
        self.assertIn("glassWindow.detach()", self.source("SearchCatalogActivity.kt"))

    def test_themed_pages_do_not_repaint_opaque_root(self):
        settings = self.source("SearchSettingsActivity.kt")
        catalog = self.source("SearchCatalogActivity.kt")
        self.assertNotIn("setBackgroundColor(palette.screen)", settings)
        self.assertNotIn("setBackgroundColor(palette.screen)", catalog)
        self.assertIn("setBackgroundColor(Color.TRANSPARENT)", settings)
        self.assertIn("setBackgroundColor(Color.TRANSPARENT)", catalog)
        ui = self.source("OmniNativeUi.kt")
        for key in ("pageBackdrop", "pageFallbackBackdrop"):
            match = re.search(r'val\s+' + key +
                r'\s*=\s*c\("(#[0-9a-fA-F]{8})",\s*"(#[0-9a-fA-F]{8})"\)', ui)
            self.assertIsNotNone(match)
            for color in match.groups():
                self.assertLess(int(color[1:3], 16), 255)

    def test_shared_control_palette_and_bar_icons(self):
        ui = self.source("OmniNativeUi.kt")
        for member in ("styleGlassInput", "styleGlassButton",
                       "tintGlassSwitch", "applySystemBarContrast"):
            self.assertIn("fun " + member, ui)
        self.assertIn("Build.VERSION.SDK_INT >= 30", ui)
        self.assertIn("OmniNativeUi.applySystemBarContrast(window, palette.dark)",
                      self.source("SearchMainActivity.kt"))
        settings = self.source("SearchSettingsActivity.kt")
        catalog = self.source("SearchCatalogActivity.kt")
        self.assertIn("OmniNativeUi.styleGlassInput", settings)
        self.assertIn("OmniNativeUi.styleGlassButton", settings)
        self.assertIn("OmniNativeUi.tintGlassSwitch", settings)
        self.assertIn("OmniNativeUi.styleGlassInput", catalog)
        self.assertIn("OmniNativeUi.styleGlassButton", catalog)

    def test_inline_feedback_and_48dp_touch_targets(self):
        panel = self.source("FloatingSearchPanel.kt")
        main = self.source("SearchMainActivity.kt")
        settings = self.source("SearchSettingsActivity.kt")
        self.assertIn("fun notice(text: String)", panel)
        self.assertIn("else panel.notice(text)", main)
        self.assertIn("LinearLayout.LayoutParams(dp(48),dp(48))", panel)
        self.assertIn("LinearLayout.LayoutParams(dp(48),dp(48)))", panel)
        self.assertIn("LinearLayout.LayoutParams(dp(48), dp(48))", settings)
        self.assertIn('contentDescription = "更多操作：" + title', settings)

    def test_catalog_filter_coalesces_text_updates_and_cleans_up(self):
        catalog = self.source("SearchCatalogActivity.kt")
        self.assertIn("private var pendingFilter: Runnable?", catalog)
        self.assertIn("ui.postDelayed(job, 140L)", catalog)
        self.assertGreaterEqual(catalog.count("pendingFilter?.let(ui::removeCallbacks)"), 2)
        self.assertIn("pendingFilter = null", catalog)

    def test_search_behavior_and_permissions_remain_unchanged(self):
        main = self.source("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("NativeLocalSearch.search(", main)
        tree = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        permissions = {node.get(ANDROID + "name")
                       for node in tree.findall("uses-permission")}
        self.assertEqual(permissions, {"android.permission.READ_CONTACTS",
                                       "android.permission.READ_CALENDAR"})
        gradle = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), 13)
        self.assertRegex(gradle, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == "__main__":
    unittest.main()
