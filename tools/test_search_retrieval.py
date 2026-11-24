"""0.26.3 source wiring guards. Runtime query fixture is JVM-only, not an Android test."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'apps/search/app/src/main/java/dev/omniflow/omniflow'
def source(name):
    return (SRC / (name + '.kt')).read_text(encoding='utf-8')

class RetrievalWiringTest(unittest.TestCase):
    def test_main_uses_one_joint_call(self):
        s = source('SearchMainActivity')
        self.assertIn('collect(if (variants.isNotEmpty()) listOf(actual) else emptyList())', s)
        self.assertIn('NativeLocalSearch.searchJoint(applicationContext, query, signal, queryScopes,', s)
        self.assertIn('NativeLocalSearch.JointSource.FAST', s)
        self.assertIn('NativeLocalSearch.searchJoint(applicationContext, actual, providerSignal, queryScopes, source)', s)
        self.assertNotIn('NativeLocalSearch.search(applicationContext, variant', s)
    def test_joint_snapshots_read_once(self):
        s = source('NativeLocalSearch').split('internal fun searchJoint', 1)[1].split('internal fun pickedShortcuts', 1)[0]
        for owner in ['launcherApps(context, cancellation, includePhonetics)', 'NativeShortcutSearch.snapshot(context, cancellation)',
                      'NativePickedShortcutStore.load(context)', 'NativeRouteStore.loadCached(context)']:
            self.assertEqual(1, s.count(owner))
        self.assertNotIn('.take(8)', s)
        self.assertNotIn('.take(12)', s)
    def test_display_cap_after_ranking(self):
        s = source('SearchMainActivity')
        # Preserve the display bound, but apply it after category selection, not before.
        self.assertIn('limit = SearchResultWindow.MAX_RANKED_CANDIDATES', s)
        self.assertIn('SearchResultWindow.build(ranked', s)
        w = source('SearchResultWindow')
        self.assertIn('limit: Int = SearchCandidatePolicy.DISPLAY_LIMIT', w)
        self.assertIn('if (values.size < limit)', w)
    def test_native_candidates_and_phrases_both_checked(self):
        s = source('UnifiedSearchRanking')
        self.assertIn('item !in verifiedTermMatches', s)
        self.assertLess(s.index('phrases.any'), s.index('item !in verifiedTermMatches'))
    def test_contact_reader_reused(self):
        s = source('NativeLocalSearch')
        self.assertEqual(1, s.count('private fun searchContacts('))
        self.assertIn('budget: SearchCandidatePolicy.RowBudget? = null', s)
        self.assertIn('CONTACT_ROWS_PER_QUERY', s)
        self.assertIn('budget?.consume()', s)
    def test_provider_calls_cancellable(self):
        s = source('NativeLocalSearch')
        self.assertIn('val contactsBudget = SearchCandidatePolicy.RowBudget', s)
        self.assertIn('checkCancellation(cancellation)', s)
        self.assertIn('catch (error: OperationCanceledException) { throw error }', s)
    def test_calendar_one_conjunction(self):
        s = source('NativeLocalSearch')
        self.assertIn('SearchCandidatePolicy.titleSelection(CalendarContract.Events.TITLE, terms)', s)
        self.assertIn('selection.args.toTypedArray()', s)
        self.assertIn('${CalendarContract.Events.DELETED} = 0', s)
    def test_provider_state_refresh_at_end(self):
        s = source('NativeLocalSearch')
        self.assertIn('contactsGranted = contactsGranted && granted(context, Manifest.permission.READ_CONTACTS)', s)
        self.assertIn('if (contactsGranted && contactStatus != "permission_denied") items += contactRows', s)
        self.assertIn('if (calendarGranted) items += calendarRows', s)
    def test_contact_identity_uses_lookup(self):
        s = source('SearchMainActivity')
        self.assertIn('"contact:" + item.id + ":" + item.lookupKey.orEmpty()', s)
    def test_source_truncation_explicit(self):
        s = source('NativeLocalSearch')
        self.assertIn('appsSnapshot.truncated', s)
        self.assertIn('shortcuts.truncated', s)
        self.assertIn('联系人读取达到本次总上限', s)
    def test_setting_aliases_intersect(self):
        s = source('NativeLocalSearch')
        self.assertIn('reduce { a, b -> a intersect b }', s)
        self.assertIn('items += matched; verified += matched', s)
    def test_visibility_filter_before_ranking(self):
        s = source('SearchMainActivity')
        start = s.index('val merged =')
        self.assertLess(s.index('SearchPersonalPolicy.visible(selectedApps[hit.packageName]', start),
                        s.index('val ranked = UnifiedSearchRanking.order', start))
    def test_landing_respects_shortcut_hidden(self):
        s = source('SearchMainActivity').split('private fun showLanding()', 1)[1].split('private fun shortcutFor', 1)[0]
        self.assertIn('SearchPersonalPolicy.visible(appChoices[it.packageName], "configured_shortcut")', s)
        self.assertIn('SearchPersonalPolicy.visible(appChoices[it.owner], "shortcut")', s)
    def test_fresh_hidden_check_and_revision(self):
        s = source('SearchAppChoices').split('fun withVisibleShortcut', 1)[1]
        self.assertIn('SearchPersonalPolicy.visible(load(app)[item.packageName], item.kind)', s)
        self.assertIn('revision == expected', s)
        self.assertIn('SearchShortcutHost.isVisible(activity)', s)
    def test_all_search_shortcuts_route_through_gate(self):
        s = source('SearchMainActivity')
        self.assertIn('SearchPersonalPolicy.shortcutKind(hit.kind)) openVisibleShortcut(hit, savedRef,', s)
        self.assertIn('openVisibleShortcut(hit, ref,', s)
        self.assertIn('currentQuery = { currentResult(raw, queryGeneration) }', s)
        self.assertIn('currentQuery = { currentResult("", queryGeneration) }', s)
        self.assertIn('currentSession = valid', s)
    def test_prompt_revalidates_session(self):
        s = source('NativeLocalSearch')
        prompt = s.split('private fun requestShortcutQuery', 1)[1].split('// Preserve the existing internal call descriptor', 1)[0]
        self.assertIn('if (!currentSession())', prompt)
        self.assertIn('currentSession = currentSession', prompt)
        self.assertIn('internal fun openConfigured(activity: Activity', s)
        self.assertIn('internal fun openConfiguredInSession(activity: Activity', s)
    def test_hide_scope_wired_to_editor(self):
        s = source('SearchPersonalActivity')
        self.assertIn('同时隐藏首页和搜索结果中的快捷入口', s)
        self.assertIn('hideShortcuts = hideShortcutsInput?.isChecked ?: value.hideShortcuts', s)
        self.assertIn('if (!checked) hideShortcutsInput?.isChecked = false', s)
    def test_old_choice_decode_and_new_version_write(self):
        s = source('SearchAppChoices')
        self.assertIn('if (!value.has("hideShortcuts")) false', s)
        self.assertIn('.put("version", 2).put("apps", rows)', s)
        self.assertIn('SearchPersonalPolicy.appSchema', s)
        self.assertNotIn('optBoolean(', s)
    def test_backup_app_partition_versioned(self):
        s = source('SearchBackupStore')
        self.assertIn('array(raw, "apps", version = 2)', s)
        self.assertIn('root.get("version") == version', s)
        self.assertIn('"apps" -> JSONObject().put("version", 2)', s)
        self.assertIn('"hideShortcuts"', s)
        self.assertIn('SearchImportPolicy.requireUnchanged', source('SearchAppChoices'))
    def test_no_new_manifest_permissions(self):
        s = (ROOT / 'apps/search/app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertNotIn('android.permission.QUERY_ALL_PACKAGES', s)
        self.assertNotIn('android.permission.WRITE_CONTACTS', s)
        self.assertNotIn('android.permission.WRITE_CALENDAR', s)
    def test_queries_not_persisted(self):
        s = source('SearchCandidatePolicy')
        self.assertNotIn('android.', s)
        self.assertNotIn('File(', s)
        self.assertIn('Query-local evidence, never persisted', source('NativeLocalSearch'))
    def test_candidate_selection_cancels_and_bounds(self):
        s = source('SearchCandidatePolicy')
        self.assertIn('checkCancelled()', s)
        self.assertIn('sorted.take(limit)', s)
        self.assertIn('matched > items.size', s)

if __name__ == '__main__':
    unittest.main()
