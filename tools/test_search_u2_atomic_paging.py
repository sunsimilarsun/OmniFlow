#!/usr/bin/env python3
"""U2 guards preserve atomic-edit coverage; catalog layout follows Product UI 1.0."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'apps/search/app'
SRC = APP / 'src/main/java/dev/omniflow/omniflow'
ANDROID = '{http://schemas.android.com/apk/res/android}'


class SearchU2AtomicPagingTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding='utf-8')

    def test_atomic_store_update_and_conflict_policy(self):
        settings = self.source('SearchSettingsActivity.kt')
        store = self.source('NativeRouteStore.kt')
        policy = self.source('SearchRuleEditPolicy.kt')
        self.assertIn('NativeRouteStore.update(applicationContext)', settings)
        self.assertIn('SearchRuleEditPolicy.reconcile(observed, updated, latest, operation)', settings)
        self.assertIn('@Synchronized fun update(context: Context', store)
        self.assertNotIn('NativeRouteStore.save(applicationContext, updated)', settings)
        for token in ('currentById[id] != before[id]', 'requestedIds == observedIds',
                      'if (latest == observed) return requested'):
            self.assertIn(token, policy)
        self.assertIn('stale reorder', policy.lower())

    def test_bounded_sources_and_catalog_pagination(self):
        settings = self.source('SearchSettingsActivity.kt')
        catalog = self.source('SearchCatalogActivity.kt')
        paging = self.source('SearchSourcePagePolicy.kt')
        self.assertIn('const val CHUNK_SIZE = 24', paging)
        self.assertIn('const val MAX_SOURCES = 264', paging)
        for value in ('SearchSourcePagePolicy.count(sourceVisibleLimit, total)',
                      'SearchSourcePagePolicy.next(sourceVisibleLimit, total)',
                      'matches.take(visibleCount)', 'matchingShortcuts.take(shortcutSlots)'):
            self.assertIn(value, settings)
        self.assertIn('SearchAccessPolicy.page(filtered, page)', catalog)
        self.assertIn('window.items.forEach(::addRow)', catalog)
        self.assertIn('page + 1 < window.pages', catalog)
        self.assertNotIn('filtered.take(80)', catalog)

    def test_settings_filter_focus_survives_rule_reload(self):
        s = self.source('SearchSettingsActivity.kt')
        for token in ('if (sourceRows != null) renderSourceRows()',
                      'val preserveList = sourceRows != null && prefs == p', 'sourceTitle?.text',
                      'prefs.copy(defaultRuleId = updated.defaultRuleId) == updated',
                      'if (defaultOnly) renderSourceRows() else render()',
                      'sourceVisibleLimit = SearchSourcePagePolicy.CHUNK_SIZE',
                      'outState.putInt(SOURCE_VISIBLE_LIMIT, sourceVisibleLimit)',
                      'sourceRows = null', 'private fun renderMinimalRecovery(',
                      'private fun drawSourceRows()',
                      'Log.e("OmniFlowSearch", "SearchSettings list render failed"',
                      '复制现有来源规则备份'):
            self.assertIn(token, s)

    def test_catalog_state_restores_with_cancellable_revalidation(self):
        code = self.source('SearchCatalogActivity.kt')
        for key in ('catalog_query', 'catalog_category', 'catalog_page', 'origin_filter'):
            self.assertRegex(code, r'outState\.put(?:Int|String)\("'+key+'"')
        self.assertIn('InputFilter.LengthFilter(200)', code)
        self.assertIn('ui.postDelayed(it, 140L)', code)
        self.assertIn('pendingFilter?.let(ui::removeCallbacks)', code)
        self.assertIn('scanSignal?.cancel()', code)
        self.assertIn('current != generation', code)

    def test_stable_safe_window_and_direct_search_unchanged(self):
        root = ET.parse(APP / 'src/main/AndroidManifest.xml').getroot()
        pages = {x.get(ANDROID+'name'): x for x in root.findall('./application/activity')}
        self.assertEqual(len(pages), 6)
        for name in ('SearchSettingsActivity', 'SearchCatalogActivity', 'SearchProductActivity'):
            self.assertEqual(pages['dev.omniflow.omniflow.'+name].get(ANDROID+'theme'), '@style/Theme.OmniFlowSearch.SafePage')
        main = self.source('SearchMainActivity.kt')
        for token in ('selected = false', 'directTarget = true', 'NativeLocalSearch.search('):
            self.assertIn(token, main)
        self.assertEqual({x.get(ANDROID+'name') for x in root.findall('uses-permission')},
                         {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR'})

    def test_unit_tests_added_and_incremental_version(self):
        junit_dir = APP / 'src/test/java/dev/omniflow/omniflow'
        for name in ('SearchRuleEditPolicyTest', 'SearchSourcePagePolicyTest'):
            self.assertIn('class '+name, (junit_dir / (name+'.kt')).read_text(encoding='utf-8'))
        build = (APP / 'build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)', build).group(1)), 14)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == '__main__':
    unittest.main()
