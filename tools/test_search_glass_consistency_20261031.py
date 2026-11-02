#!/usr/bin/env python3
"""Static glass regressions, updated for Product UI 1.0. Not Android rendering."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'apps/search/app/src/main'
SRC = MAIN / 'java/dev/omniflow/omniflow'
ANDROID = '{http://schemas.android.com/apk/res/android}'


class SearchVisualConsistencyTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding='utf-8')

    def test_main_is_frosted_and_managers_use_safe_theme(self):
        activities = ET.parse(MAIN / 'AndroidManifest.xml').findall('./application/activity')
        self.assertEqual(len(activities), 6)
        names = {x.get(ANDROID+'name'): x for x in activities}
        self.assertEqual(names['dev.omniflow.omniflow.SearchMainActivity'].get(ANDROID+'theme'), '@style/SearchTransparentWindow')
        for name in ('SearchSettingsActivity', 'SearchCatalogActivity', 'SearchProductActivity'):
            self.assertEqual(names['dev.omniflow.omniflow.'+name].get(ANDROID+'theme'), '@style/Theme.OmniFlowSearch.SafePage')
        self.assertEqual(sum(x.get(ANDROID+'exported') == 'true' for x in activities), 1)

    def test_page_glass_preserves_controls_but_disables_fullscreen_blur(self):
        page = self.source('SearchGlassPageWindow.kt')
        for token in ('FLAG_BLUR_BEHIND', 'FLAG_DIM_BEHIND',
                      'window.setBackgroundDrawable(ColorDrawable(surface))', 'appearance.screen'):
            self.assertIn(token, page)
        for token in ('setBlurBehindRadius(', 'addCrossWindowBlurEnabledListener', 'removeCrossWindowBlurEnabledListener'):
            self.assertNotIn(token, page)
        for name in ('SearchSettingsActivity.kt', 'SearchCatalogActivity.kt'):
            self.assertIn('glassWindow.attach()', self.source(name))
            self.assertIn('glassWindow.detach()', self.source(name))

    def test_themed_pages_do_not_repaint_opaque_root(self):
        for name in ('SearchSettingsActivity.kt', 'SearchCatalogActivity.kt'):
            self.assertNotIn('setBackgroundColor(palette.screen)', self.source(name))
            self.assertIn('setBackgroundColor(Color.TRANSPARENT)', self.source(name))
        code = self.source('OmniNativeUi.kt')
        for key in ('pageBackdrop', 'pageFallbackBackdrop'):
            match = re.search(r'val\s+'+key+r'\s*=\s*c\("(#[0-9a-fA-F]{8})",\s*"(#[0-9a-fA-F]{8})"\)', code)
            self.assertIsNotNone(match)
            for color in match.groups():
                self.assertLess(int(color[1:3], 16), 255)

    def test_shared_control_palette_and_bar_icons(self):
        code = self.source('OmniNativeUi.kt')
        for member in ('styleGlassInput', 'styleGlassButton', 'tintGlassSwitch', 'applySystemBarContrast'):
            self.assertIn('fun '+member, code)
        self.assertIn('Build.VERSION.SDK_INT >= 30', code)
        self.assertIn('OmniNativeUi.applySystemBarContrast(window, palette.dark)', self.source('SearchMainActivity.kt'))
        for name in ('SearchSettingsActivity.kt', 'SearchCatalogActivity.kt'):
            self.assertIn('OmniNativeUi.styleGlassInput', self.source(name))
            self.assertIn('OmniNativeUi.styleGlassButton', self.source(name))
        self.assertIn('OmniNativeUi.tintGlassSwitch', self.source('SearchSettingsActivity.kt'))

    def test_inline_feedback_and_48dp_touch_targets(self):
        panel = self.source('FloatingSearchPanel.kt')
        self.assertIn('fun notice(text: String)', panel)
        self.assertIn('else panel.notice(text)', self.source('SearchMainActivity.kt'))
        self.assertRegex(panel, r'LinearLayout.LayoutParams\(dp\(48\),\s*dp\(48\)\)')
        settings = self.source('SearchSettingsActivity.kt')
        self.assertIn('LinearLayout.LayoutParams(dp(48), dp(48))', settings)
        self.assertIn('contentDescription = "更多操作：" + title', settings)

    def test_catalog_filter_coalesces_text_updates_and_cleans_up(self):
        code = self.source('SearchCatalogActivity.kt')
        self.assertIn('private var pendingFilter: Runnable?', code)
        self.assertIn('ui.postDelayed(it, 140L)', code)
        self.assertGreaterEqual(code.count('pendingFilter?.let(ui::removeCallbacks)'), 2)
        self.assertIn('pendingFilter = null', code)

    def test_search_behavior_and_permissions_remain_unchanged(self):
        main = self.source('SearchMainActivity.kt')
        for token in ('selected = false', 'directTarget = true', 'NativeLocalSearch.search('):
            self.assertIn(token, main)
        root = ET.parse(MAIN / 'AndroidManifest.xml').getroot()
        self.assertEqual({p.get(ANDROID+'name') for p in root.findall('uses-permission')},
                         {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR'})
        gradle = (ROOT / 'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)', gradle).group(1)), 14)
        self.assertRegex(gradle, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == '__main__':
    unittest.main()
