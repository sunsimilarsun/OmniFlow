#!/usr/bin/env python3
"""Historical UI guards aligned to Product UI 1.0; source checks, not Android rendering."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'apps/search/app/src/main'
SRC = MAIN / 'java/dev/omniflow/omniflow'
ANDROID = '{http://schemas.android.com/apk/res/android}'


class SearchV0227DemoParityTest(unittest.TestCase):
    def source(self, filename):
        return (SRC / filename).read_text(encoding='utf-8')

    def test_search_has_demo_style_helper_and_local_result_filter_chips(self):
        panel = self.source('FloatingSearchPanel.kt')
        for value in ('本机优先 · 按需联网', '范围与权限', 'private fun renderScopes()',
                      'SearchResultScope.choices', 'fun resultHeading(', 'OmniGlyph("more",',
                      'LinearLayout.LayoutParams(dp(48), dp(48))'):
            self.assertIn(value, panel)
        self.assertNotIn('surface.addView(sourceName)', panel)
        self.assertIn('默认搜索方式 $name，点击立即搜索', panel)

    def test_scope_filters_existing_results_not_provider_permissions(self):
        scope = self.source('SearchResultScope.kt')
        main = self.source('SearchMainActivity.kt')
        for kind in ('ALL', 'APP', 'SHORTCUT', 'CONTACT', 'CALENDAR', 'SETTING'):
            self.assertIn('const val ' + kind, scope)
        for kind in ('picked_shortcut', 'configured_shortcut', 'static_shortcut', 'calculator'):
            self.assertIn('"' + kind + '"', scope)
        for value in ('private var resultScope = SearchResultScope.ALL',
                      'lastPresented = PresentedResult(', 'SearchResultScope.accepts(resultScope, it.kind)',
                      'panel.setResultScope(resultScope', 'panel.resultHeading(',
                      'directTarget = true', 'selected = false'):
            self.assertIn(value, main)

    def test_source_manager_uses_three_summary_metrics_and_horizontal_chips(self):
        settings = self.source('SearchSettingsActivity.kt')
        for text in ('统一入口列表', '网页搜索', '应用内搜索', '快捷入口',
                     'private fun showSourceSummary(', 'refreshSourceSummary()',
                     'sourceSummaryNumbers', 'sourceFilterButtons', 'HorizontalScrollView(this)',
                     'sourceCategory = position', 'SearchSourcePagePolicy.count(sourceVisibleLimit, total)',
                     'SearchRuleEditPolicy.reconcile(', 'compactSourceRow('):
            self.assertIn(text, settings)

    def test_catalog_filters_existing_channels_and_uses_bounded_pages(self):
        catalog = self.source('SearchCatalogActivity.kt')
        for value in ('private fun renderFilters()', 'SearchProductUi.chips(', 'originFilter',
                      'return when (categoryIndex)',
                      'SearchEntryCatalog.discover(applicationContext, cancellation)',
                      'SearchAccessPolicy.page(filtered, page)'):
            self.assertIn(value, catalog)
        self.assertNotIn('root.addView(category,', catalog)

    def test_main_menu_is_bottom_sheet_but_has_safe_platform_fallback(self):
        menu = self.source('SearchGlassMenu.kt')
        main = self.source('SearchMainActivity.kt')
        for value in ('class Item(', 'Dialog(activity)', 'setGravity(Gravity.BOTTOM)'):
            self.assertIn(value, menu)
        self.assertNotIn('setBlurBehindRadius(', menu)
        for value in ('SearchGlassMenu.show(this', 'Log.e("OmniFlowSearch", "Glass menu fallback"',
                      'AlertDialog.Builder(this).setTitle', 'openSettings()'):
            self.assertIn(value, main)

    def test_safe_window_and_permissions_are_not_changed(self):
        manifest = ET.parse(MAIN / 'AndroidManifest.xml').getroot()
        activities = {item.get(ANDROID+'name'): item.get(ANDROID+'theme')
                      for item in manifest.findall('./application/activity')}
        self.assertEqual(activities['dev.omniflow.omniflow.SearchMainActivity'], '@style/SearchTransparentWindow')
        for name in ('SearchSettingsActivity', 'SearchCatalogActivity', 'SearchProductActivity'):
            self.assertEqual(activities['dev.omniflow.omniflow.'+name], '@style/Theme.OmniFlowSearch.SafePage')
        self.assertEqual({p.get(ANDROID+'name') for p in manifest.findall('uses-permission')},
                         {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR'})
        self.assertNotIn('setBlurBehindRadius(', self.source('SearchGlassPageWindow.kt'))

    def test_version_and_unit_test_are_new_candidate_not_old_release(self):
        gradle = (ROOT / 'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)', gradle).group(1)), 14)
        self.assertRegex(gradle, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')
        unit = (ROOT / 'apps/search/app/src/test/java/dev/omniflow/omniflow/SearchResultScopeTest.kt').read_text(encoding='utf-8')
        self.assertIn('class SearchResultScopeTest', unit)
        self.assertIn('filtersOnlyAlreadyRetrievedLocalResultKinds', unit)


if __name__ == '__main__':
    unittest.main()
