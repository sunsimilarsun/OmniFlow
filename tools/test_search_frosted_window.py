#!/usr/bin/env python3
"""Static transparent-window guards; not emulator, Lint, Gradle, or device tests."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'apps/search/app/src/main'
SRC = MAIN / 'java/dev/omniflow/omniflow'
ANDROID = '{http://schemas.android.com/apk/res/android}'


class FrostedSearchWindowTest(unittest.TestCase):
    def read(self, filename):
        return (SRC / filename).read_text(encoding='utf-8')

    def test_search_host_is_translucent_and_manager_pages_are_safe(self):
        app = ET.parse(MAIN / 'AndroidManifest.xml').getroot().find('application')
        self.assertEqual(app.get(ANDROID+'theme'), '@android:style/Theme.Material.Light.NoActionBar')
        activities = {a.get(ANDROID+'name'): a for a in app.findall('activity')}
        self.assertEqual(len(activities), 6)
        launcher = activities['dev.omniflow.omniflow.SearchMainActivity']
        self.assertEqual(launcher.get(ANDROID+'theme'), '@style/SearchTransparentWindow')
        self.assertEqual(launcher.get(ANDROID+'exported'), 'true')
        for page in ('SearchSettingsActivity', 'SearchCatalogActivity', 'SearchProductActivity'):
            activity = activities['dev.omniflow.omniflow.'+page]
            self.assertEqual(activity.get(ANDROID+'theme'), '@style/Theme.OmniFlowSearch.SafePage')
            self.assertEqual(activity.get(ANDROID+'exported'), 'false')
        for page in ('SearchMainActivity', 'SearchSettingsActivity', 'SearchCatalogActivity',
                     'SearchShortcutsActivity', 'SearchProductActivity'):
            self.assertEqual(activities['dev.omniflow.omniflow.'+page].get(ANDROID+'windowSoftInputMode'), 'adjustResize')

    def test_safe_pages_are_opaque_with_nonblack_window_background(self):
        root = ET.parse(MAIN / 'res/values/styles.xml').getroot()
        theme = root.find("./style[@name='Theme.OmniFlowSearch.SafePage']")
        self.assertIsNotNone(theme)
        values = {i.get('name'): (i.text or '').strip() for i in theme.findall('item')}
        self.assertEqual(values['android:windowIsTranslucent'], 'false')
        self.assertEqual(values['android:backgroundDimEnabled'], 'false')
        self.assertEqual(values['android:windowBackground'], '@color/search_safe_page_background')
        for folder in ('values', 'values-night'):
            color = ET.parse(MAIN / ('res/'+folder+'/colors.xml')).getroot().find("./color[@name='search_safe_page_background']")
            self.assertIsNotNone(color)
            self.assertNotEqual((color.text or '').lower().strip(), '#000000')

    def test_translucent_theme_does_not_dim_the_underlying_app(self):
        style = ET.parse(MAIN / 'res/values/styles.xml').getroot().find("./style[@name='Theme.OmniFlowSearch.Frosted']")
        self.assertIsNotNone(style)
        values = {i.get('name'): (i.text or '').strip() for i in style.findall('item')}
        self.assertEqual(values['android:windowIsTranslucent'], 'true')
        self.assertEqual(values['android:windowIsFloating'], 'false')
        self.assertEqual(values['android:backgroundDimEnabled'], 'false')
        for key in ('android:windowBackground', 'android:statusBarColor', 'android:navigationBarColor'):
            self.assertEqual(values[key], '@android:color/transparent')

    def test_component_blur_does_not_reintroduce_a_fullscreen_scrim(self):
        code = self.read('SearchMainActivity.kt')
        component = self.read('SearchComponentGlass.kt')
        for token in ('setBlurBehindRadius(', 'palette.backdrop', 'palette.fallbackBackdrop'):
            self.assertNotIn(token, code)
        for token in ('window.setBackgroundBlurRadius(0)', 'window.setDimAmount(0f)',
                      'root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }',
                      'SearchComponentGlass(this, root', 'panel.glassSurfaces()'):
            self.assertIn(token, code)
        for token in ('addCrossWindowBlurEnabledListener', 'removeCrossWindowBlurEnabledListener',
                      'TYPE_APPLICATION_MEDIA', 'FLAG_NOT_TOUCHABLE', 'notify(false)'):
            self.assertIn(token, component)

    def test_backdrops_remain_transparent_in_both_themes(self):
        code = self.read('OmniNativeUi.kt')
        matches = {name: (light, night) for name, light, night in re.findall(
            r'val\s+(\w+)\s*=\s*c\("(#[0-9a-fA-F]{8})",\s*"(#[0-9a-fA-F]{8})"\)', code)}
        for key in ('glass', 'glassHighlight', 'glassBlur', 'backdrop', 'fallbackBackdrop'):
            self.assertIn(key, matches)
            for color in matches[key]:
                alpha = int(color[1:3], 16)
                self.assertLess(alpha, 255)
                if key == 'backdrop':
                    self.assertLessEqual(alpha, 0x35)
                if key == 'fallbackBackdrop':
                    self.assertGreaterEqual(alpha, 0x35)
                    self.assertLessEqual(alpha, 0x80)
        self.assertIn('palette.glassBlur else palette.glassHighlight', code)
        self.assertIn('palette.glass)', code)
        self.assertIn('setBackgroundColor(Color.TRANSPARENT)', self.read('FloatingSearchPanel.kt'))

    def test_search_actions_unchanged(self):
        main = self.read('SearchMainActivity.kt')
        for token in ('selected = false', 'directTarget = true', 'NativeLocalSearch.search('):
            self.assertIn(token, main)
        self.assertIn('SourcePolicy', self.read('SearchSourcePolicy.kt'))


if __name__ == '__main__':
    unittest.main()
