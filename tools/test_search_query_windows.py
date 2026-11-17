"""Query/window/dispatch wiring guards. These checks do not simulate Android runtime."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'apps/search/app/src/main/java/dev/omniflow/omniflow'
def source(name):
    return (SRC / (name + '.kt')).read_text(encoding='utf-8')

class QueryWindowWiring(unittest.TestCase):
    def test_static_snapshot_read_once(self):
        s = source('SearchStaticShortcutQuery')
        self.assertEqual(s.count('NativeStaticShortcutStore.load(context)'), 1)
        self.assertNotIn('.take(8)', s)
        self.assertNotIn('NativeStaticShortcuts.scan', s)
        self.assertNotIn('prepare(', s)
    def test_static_full_query_single_dispatch(self):
        s = source('SearchMainActivity')
        block = s.split('val staticQueries =', 1)[1].split('fun provider(', 1)[0]
        self.assertIn('listOf(actual)', block)
        self.assertIn('choicesReady', block)
        self.assertNotIn('NativeStaticShortcutStore.search(', s)
        self.assertEqual(block.count('SearchStaticShortcutQuery.search(applicationContext, query, staticSignal, false)'), 1)
        self.assertIn('SearchQueryBatchPolicy.collect(staticQueries, checkEnrichment', s)
        self.assertIn('SearchStaticShortcutQuery.search(applicationContext, query, enrichmentSignal)', s)
    def test_static_hide_before_scoring(self):
        s = source('SearchStaticShortcutQuery')
        self.assertLess(s.index('!includeOwner(ref.owner)'), s.index('SearchCandidatePolicy.rank'))
    def test_static_real_fields_and_existing_matcher(self):
        s = source('SearchStaticShortcutQuery')
        self.assertIn('listOf(ref.label, ref.appLabel, ref.owner)', s)
        self.assertIn('NativeLocalSearch.readingForMatching(value)', s)
        self.assertIn('NativeAppNameMatcher.rank', s)
        self.assertIn('NativeStaticShortcutStore.item(ref, rank)', s)
    def test_static_identity_not_recreated(self):
        s = source('NativeStaticShortcutStore')
        for marker in ['contentId = ref.fingerprint', 'componentName = ref.launcher',
                       'ref.fingerprint == item.contentId', 'NativeStaticShortcuts.prepare(app, ref)']:
            self.assertIn(marker, s)
    def test_cancellation_static_and_rank(self):
        self.assertIn('cancellation.throwIfCanceled()', source('SearchStaticShortcutQuery'))
        self.assertIn('Thread.currentThread().isInterrupted', source('SearchStaticShortcutQuery'))
        self.assertGreaterEqual(source('UnifiedSearchRanking').count('checkCancelled()'), 5)
        self.assertIn('checkCancelled = checkCancelled', source('SearchMainActivity'))
    def test_phrases_prepared_once_before_rows(self):
        s = source('UnifiedSearchRanking')
        self.assertLess(s.index('val phrases ='), s.index('val rows ='))
        self.assertLess(s.index('phrases.any'), s.index('item !in verifiedTermMatches'))
    def test_no_duplicate_complete_app_hits(self):
        s = source('SearchMainActivity').split('val merged =', 1)[1].split('val status =', 1)[0]
        self.assertNotIn('fullQueryAppHits +', s)
    def test_result_windows_no_provider_or_storage(self):
        s = source('SearchResultWindow')
        for bad in ['android.', 'Context', 'SharedPreferences', 'load(', 'ContentResolver']:
            self.assertNotIn(bad, s)
        self.assertIn('SearchResultScope.accepts(scope, type)', s)
        self.assertIn('MAX_RANKED_CANDIDATES = 4096', s)
    def test_scope_before_cap(self):
        s = source('SearchResultWindow')
        self.assertLess(s.index('SearchResultScope.accepts'), s.index('if (values.size < limit)'))
        self.assertIn('counts[scope] = counts.getValue(scope) + 1', s)
    def test_ui_uses_same_query_projection(self):
        s = source('SearchMainActivity')
        self.assertIn('windows?.page(resultScope)', s)
        self.assertIn('presentBatch(query, cached.batch)', s)
        self.assertIn('safe.issues, safe.windows, safe.pendingSources)', s)
        selection = s.split('private fun selectResultScope', 1)[1].split('private fun restoreScopeScroll', 1)[0]
        self.assertNotIn('scheduleSearch(', selection)
        self.assertNotIn('searchJoint(', selection)
    def test_counts_not_advertised_as_global_total(self):
        s = source('SearchMainActivity')
        self.assertIn('当前分类本批匹配', s)
        self.assertIn('仅代表已处理候选', s)
    def test_snapshot_released_and_no_cancelled_post(self):
        s = source('SearchMainActivity')
        self.assertIn('lastPresented = null', s.split('override fun onPause()', 1)[1].split('override fun onActivityResult', 1)[0])
        self.assertIn('if (signal.isCanceled || Thread.currentThread().isInterrupted) return@submit', s)
    def test_static_adapter_preserves_caller_guard(self):
        s = source('NativeStaticShortcutStore')
        self.assertIn('NativeLocalSearch.openInSession(activity, item, isCurrentSession, completed)', s)
        self.assertNotIn('NativeLocalSearch.openAsync(activity, item, completed)', s)
    def test_creator_post_rechecks_guard(self):
        s = source('NativeLocalSearch').split('internal fun openInSession', 1)[1].split('private fun requestShortcutQuery', 1)[0]
        self.assertIn('currentSession() && !activity.isFinishing', s)
        self.assertIn('SearchShortcutHost.isVisible(activity)', s)
        callback = s.split('main.post {', 1)[1]
        self.assertLess(callback.index('if (!valid())'), callback.index('activity.startActivity(target)'))
    def test_keep_legacy_internal_signatures(self):
        s = source('NativeLocalSearch')
        self.assertIn('fun openAsync(activity: Activity, item: Item, completed:', s)
        self.assertIn('internal fun openConfigured(activity: Activity', s)
    def test_no_schema_or_permission_changes(self):
        manifest = (ROOT / 'apps/search/app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertNotIn('android.permission.QUERY_ALL_PACKAGES', manifest)
        self.assertNotIn('android.permission.WRITE_CONTACTS', manifest)
        for name in ['SearchStaticShortcutQuery', 'SearchResultWindow']:
            s = source(name)
            self.assertNotIn('getSharedPreferences', s)
            self.assertNotIn('startActivity', s)

if __name__ == '__main__':
    unittest.main()
