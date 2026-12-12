#!/usr/bin/env python3
"""Static source regression gates for the translucent Search window.

Run: python -m unittest tools.test_search_frosted_window
These are NOT Android emulator, Lint, Gradle, or on-device rendering tests.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "apps/search/app/src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class FrostedSearchWindowTest(unittest.TestCase):
    def read(self, filename):
        return (SRC / filename).read_text(encoding="utf-8")

    def test_search_host_is_translucent_and_manager_pages_are_safe(self):
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        app = root.find("application")
        self.assertEqual(app.get(ANDROID + "theme"),
                         "@android:style/Theme.Material.Light.NoActionBar")
        activities = {
            activity.get(ANDROID + "name"): activity
            for activity in app.findall("activity")
        }
        self.assertEqual({name.rsplit(".", 1)[-1] for name in activities}, {
            "SearchMainActivity", "SearchSettingsActivity", "SearchCatalogActivity",
            "SearchPageSetupActivity",
            "SearchProductActivity", "SearchAccessActivity", "SearchShortcutsActivity",
            "SearchPersonalActivity", "SearchBackupActivity", "SearchSettingsHubActivity",
            "SearchIconSettingsActivity", "SearchAppearanceEditorActivity",
            "SearchQuickActionsActivity", "SearchAdvancedActionsActivity", "SearchQrActivity", "SearchTextSelectionActivity"})
        launcher = activities["dev.omniflow.omniflow.SearchMainActivity"]
        self.assertEqual(launcher.get(ANDROID + "theme"),
                         "@style/SearchTransparentWindow")
        self.assertEqual(launcher.get(ANDROID + "exported"), "true")
        for page in ("SearchSettingsActivity", "SearchCatalogActivity", "SearchProductActivity", "SearchAccessActivity", "SearchAppearanceEditorActivity"):
            activity = activities["dev.omniflow.omniflow." + page]
            self.assertEqual(activity.get(ANDROID + "theme"),
                             "@style/Theme.OmniFlowSearch.SafePage")
            self.assertEqual(activity.get(ANDROID + "exported"), "false")
        # Access diagnostics has no text input; resize is a contract of search/edit pages.
        for page in ("SearchMainActivity", "SearchSettingsActivity",
                     "SearchCatalogActivity", "SearchShortcutsActivity", "SearchProductActivity", "SearchAppearanceEditorActivity"):
            activity = activities["dev.omniflow.omniflow." + page]
            self.assertEqual(activity.get(ANDROID + "windowSoftInputMode"),
                             "adjustResize")

    def test_safe_pages_are_opaque_with_nonblack_window_background(self):
        root = ET.parse(MAIN / "res/values/styles.xml").getroot()
        theme = root.find("./style[@name='Theme.OmniFlowSearch.SafePage']")
        self.assertIsNotNone(theme)
        values = {
            item.get("name"): (item.text or "").strip()
            for item in theme.findall("item")
        }
        self.assertEqual(values["android:windowIsTranslucent"], "false")
        self.assertEqual(values["android:backgroundDimEnabled"], "false")
        self.assertEqual(values["android:windowBackground"],
                         "@color/search_safe_page_background")
        day = ET.parse(MAIN / "res/values/colors.xml").getroot()
        night = ET.parse(MAIN / "res/values-night/colors.xml").getroot()
        for root in (day, night):
            color = root.find("./color[@name='search_safe_page_background']")
            self.assertIsNotNone(color)
            value = (color.text or "").lower().strip()
            self.assertNotEqual(value, "#000000")

    def test_translucent_theme_does_not_dim_the_underlying_app(self):
        root = ET.parse(MAIN / "res/values/styles.xml").getroot()
        style = root.find("./style[@name='Theme.OmniFlowSearch.Frosted']")
        self.assertIsNotNone(style)
        values = {
            item.get("name"): (item.text or "").strip()
            for item in style.findall("item")
        }
        self.assertEqual(values["android:windowIsTranslucent"], "true")
        self.assertEqual(values["android:windowIsFloating"], "false")
        self.assertEqual(values["android:windowBackground"],
                         "@android:color/transparent")
        self.assertEqual(values["android:backgroundDimEnabled"], "false")
        self.assertEqual(values["android:statusBarColor"],
                         "@android:color/transparent")
        self.assertEqual(values["android:navigationBarColor"],
                         "@android:color/transparent")

    def test_component_blur_does_not_reintroduce_a_fullscreen_scrim(self):
        code = self.read("SearchMainActivity.kt")
        component = self.read("SearchComponentGlass.kt")
        self.assertNotIn("setBlurBehindRadius(", code)
        self.assertNotIn("palette.backdrop", code)
        self.assertNotIn("palette.fallbackBackdrop", code)
        self.assertIn("window.setBackgroundBlurRadius(0)", code)
        self.assertIn("window.setDimAmount(0f)", code)
        self.assertIn("root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }", code)
        self.assertIn("SearchComponentGlass(this, root", code)
        self.assertIn("panel.glassSurfaces()", code)
        for token in ("addCrossWindowBlurEnabledListener", "removeCrossWindowBlurEnabledListener",
                      "TYPE_APPLICATION_MEDIA", "FLAG_NOT_TOUCHABLE", "notify(false)"):
            self.assertIn(token, component)

    def test_backdrops_remain_transparent_in_both_themes(self):
        code = self.read("OmniNativeUi.kt")
        matches = dict(
            (name, (light, night))
            for name, light, night in re.findall(
                r'val\s+(\w+)\s*=\s*c\("(#[0-9a-fA-F]{8})",\s*"(#[0-9a-fA-F]{8})"\)',
                code
            )
        )
        for key in ("glass", "glassFocused", "glassBlur",
                    "backdrop", "fallbackBackdrop"):
            self.assertIn(key, matches)
            for color in matches[key]:
                alpha = int(color[1:3], 16)
                self.assertLess(alpha, 255, key + " must not be opaque")
                if key == "backdrop":
                    self.assertLessEqual(alpha, 0x35)
                if key == "fallbackBackdrop":
                    self.assertGreaterEqual(alpha, 0x35)
                    self.assertLessEqual(alpha, 0x80)
        self.assertIn("val glassHighlight get() = glassFocused", code)
        self.assertIn("palette.glassBlur else palette.glassHighlight", code)
        self.assertIn("palette.glass)", code)
        self.assertIn("setBackgroundColor(Color.TRANSPARENT)",
                      self.read("FloatingSearchPanel.kt"))

    def test_search_actions_unchanged(self):
        main = self.read("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("SourcePolicy", self.read("SearchSourcePolicy.kt"))
        self.assertIn("NativeLocalSearch.searchJoint(", main)


if __name__ == "__main__":
    unittest.main()
