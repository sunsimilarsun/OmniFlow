"""0.26.1 wiring guards. JVM policies are exercised separately; no device-success inference."""
from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'apps/search/app/src/main/java/dev/omniflow/omniflow'
def text(name): return (SRC/(name+'.kt')).read_text(encoding='utf-8')
class SearchOptimizationSourceTest(unittest.TestCase):
    def test_optional_load_is_not_startup_dependency(self):
        s=text('SearchMainActivity')
        core=s[s.index('private fun loadSettingsAndSources'):s.index('private fun loadPersonalExtras')]
        self.assertNotIn('SearchHistoryStore.load',core)
        self.assertNotIn('SearchAppChoices.candidates',core)
        self.assertLess(core.index('scheduleSearch(panel.input.text.toString())'),core.index('loadPersonalExtras(loadId)'))
    def test_hidden_preferences_remain_required(self):
        s=text('SearchMainActivity');self.assertIn('appChoicesReady = loaded.choices.isSuccess',s)
        self.assertIn('SearchPersonalPolicy.visible(selectedApps[hit.packageName], hit.kind, choicesReady)',s)
        self.assertIn('kind == "app" -> ready && choice?.hidden != true',text('SearchPersonalPolicy'))
    def test_extra_completion_does_not_restart_query(self):
        s=text('SearchMainActivity');part=s[s.index('private fun loadPersonalExtras'):s.index('private fun scheduleSearch')]
        self.assertNotIn('scheduleSearch(',part);self.assertIn('panel.input.text.isNullOrBlank()',part)
    def test_load_jobs_bounded(self):
        s=text('SearchLoadCoordinator');self.assertIn('ArrayBlockingQueue<Runnable>(1)',s)
        self.assertIn('active?.cancel(true)',s);self.assertIn('worker.purge()',s);self.assertIn('worker.shutdownNow()',s)
    def test_pause_cancels_loads(self):
        s=text('SearchMainActivity');part=s[s.index('override fun onPause()'):s.index('override fun onActivityResult')]
        self.assertIn('configurationLoader.cancel(); personalLoader.cancel()',part)
        self.assertIn('historyTicket = null',part)
    def test_dispose_cancels_all_loaders(self):
        s=text('SearchMainActivity');self.assertIn('configurationLoader.close(); personalLoader.close()',s)
    def test_query_dedup_is_wired(self):
        self.assertIn('SearchQueryBatchPolicy.variants(parsed)',text('SearchMainActivity'))
    def test_failure_batch_is_wired(self):
        s=text('SearchMainActivity');self.assertIn('SearchQueryBatchPolicy.collect',s)
        self.assertIn('{ it is OperationCanceledException }',s);self.assertIn('currentLocal.failures > 0',s)
        self.assertIn('enriched?.local?.takeIf { it.failures == 0 }',s)
        # Optional phonetics fall back to the independently delivered saved-static lane.
        self.assertIn('enriched?.static?.takeIf { it.failures == 0 }',s)
        self.assertIn('?: update?.values?.get("saved_static")?.static ?: staticResult',s)
    def test_all_keyword_statuses_merged(self):
        s=text('SearchMainActivity');self.assertIn('SearchQueryBatchPolicy.mergeStatus(results.map(field))',s)
        self.assertIn('contactsStatus = merge { it.contactsStatus }',s)
        self.assertIn('calendarStatus = merge { it.calendarStatus }',s)
    def test_revoked_private_results_removed(self):
        s=text('SearchMainActivity')
        self.assertIn('status.contactsGranted && hasPermission(Manifest.permission.READ_CONTACTS)',s)
        self.assertIn('status.calendarGranted && hasPermission(Manifest.permission.READ_CALENDAR)',s)
        delivery=s[s.index('private fun presentBatch'):s.index('private fun mergedQueryStatus')]
        self.assertIn('hasPermission(Manifest.permission.READ_CONTACTS)',delivery)
        self.assertIn('hasPermission(Manifest.permission.READ_CALENDAR)',delivery)
        self.assertIn('SearchResultWindow.withPersonalAccess',delivery)
    def test_no_false_permission_when_not_queried(self):
        s=text('SearchMainActivity')
        footer=s[s.index('private fun renderResultFooter'):s.index('private fun showLanding')]
        # Authorization now lives in settings. Pending and denied are not presented as query errors.
        self.assertIn('"permission_denied", "permission_required", "host_permission_required"',footer)
        self.assertIn('pendingSources.isNotEmpty()',footer)
        self.assertNotIn('openAccessModes()',footer)
        self.assertNotIn('开启联系人搜索',footer)
    def test_failure_not_presented_as_empty(self):
        self.assertIn('本次检索未完整返回',text('SearchMainActivity'))
    def test_pinned_receipt_not_orphaned(self):
        s=text('NativeSystemShortcutStore');part=s[s.index('@Synchronized fun remove'):s.index('fun openAsync')]
        self.assertIn('SearchPinPolicy.requireRemovable(ref.key in pins)',part)
        self.assertNotIn('SearchPinnedShortcuts.unpin(',part)
    def test_null_system_pin_list_fails_closed(self):
        s=text('SearchPinnedShortcuts');part=s[s.index('private fun ownPins'):s.index('@Suppress')]
        self.assertNotIn('.orEmpty()',part);self.assertIn('?: error(',part)
    def test_pin_sets_confirm_exactly(self):
        s=text('SearchPinnedShortcuts');self.assertIn('requireExactReceipt(desired.toSet(), confirmed)',s)
        self.assertIn('requireExactReceipt(before - ref.id, confirmed)',s)
    def test_delete_ui_does_not_offer_orphaning(self):
        self.assertIn('isEnabled = !busy && !pins.containsKey(ref.key)',text('SearchPersonalActivity'))
    def test_strict_history_and_preference_fields(self):
        for name in ('SearchHistoryStore','SearchAppChoices'):
            self.assertIn('SearchPersonalPolicy.appSchema' if name == 'SearchAppChoices' else 'SearchValuePolicy.versionOne',text(name))
            self.assertNotIn('getString(',text(name))
        self.assertIn('SearchValuePolicy.nonNegativeLong',text('SearchHistoryStore'))
    def test_assistant_stale_refresh_invalidated(self):
        s=text('SearchAccessActivity');self.assertIn('private fun beginAssistantRequest()',s)
        begin=s[s.index('private fun beginAssistantRequest'):s.index('private fun refresh')]
        self.assertLess(begin.index('monitor.stop()'),begin.index('assistantPending = true'))
        monitor=text('SearchPermissionStateMonitor')
        stop=monitor[monitor.index('fun stop()'):monitor.index('fun close()')]
        self.assertIn('generation++',stop)
        self.assertIn('ui.removeCallbacksAndMessages(null)',stop)
        self.assertIn('reader.cancel()',stop)
        self.assertIn('if (!active || generation != token || !current()) return@post',monitor)
        self.assertGreaterEqual(s.count('beginAssistantRequest()'),3)
    def test_root_return_consent_not_persisted_for_replay(self):
        s=text('SearchAccessActivity');self.assertIn('verifyAfterManager = retained?.verifyAfterManager ?: false',s)
        self.assertIn('onRetainNonConfigurationInstance',s)
        save=s[s.index('override fun onSaveInstanceState'):s.index('private fun beginAssistantRequest')]
        self.assertNotIn('putBoolean("verifyAfterManager"',save)
        self.assertNotIn('putString("rootMessage"',save)
    def test_manager_duplicate_click_protected(self):
        s=text('SearchAccessActivity');self.assertIn('if (!resumed || rootBusy || managerBusy) return',s)
        self.assertIn('managerJob?.cancel(true)',s)
    def test_root_stderr_failure_checked(self):
        self.assertIn('error.failed.get()',text('SearchRootProbe'))
    def test_icon_generation_keyed_and_paused(self):
        self.assertIn('"$generation/$owner/$id/',text('SearchShortcutIcons'))
        self.assertGreaterEqual(text('SearchMainActivity').count('SearchShortcutIcons.clear()'),2)
    def test_query_empty_phrase_reported(self):
        self.assertIn('if (emptyPhrase)',text('SearchQueryParser'))
    def test_three_policy_consumers_share_folding(self):
        self.assertIn('SearchQueryBatchPolicy.fold(text)',text('UnifiedSearchRanking'))
        self.assertIn('SearchQueryBatchPolicy.fold(text)',text('SearchPersonalPolicy'))
    def test_manager_generation_not_shared_with_assistant(self):
        s=text('SearchAccessActivity');part=s[s.index('private fun openRootManager'):s.index('private fun render')]
        self.assertIn('++managerGeneration',part);self.assertIn('epoch != managerGeneration',part)
    def test_renamed_pin_receipt_preserved_after_revalidation(self):
        s=text('NativeSystemShortcutStore');part=s[s.index('@Synchronized fun save'):s.index('@Synchronized fun pin')]
        self.assertIn('SearchPinnedShortcuts.validate(context, ref, it)',part)
        self.assertNotIn('pins - ref.key',part)
    def test_dispatch_waits_for_current_config(self):
        s=text('SearchMainActivity')
        for start,end in [('private fun executeRule','private fun sourceGlyph'),('private fun openShortcut','private fun submitSearch')]:
            part=s[s.index(start):s.index(end)]
            self.assertIn('!resumedForInput || loading || !configurationReady',part)
            self.assertIn('sourceRules.none { it == rule && it.enabled }',part)
    def test_pins_sort_cheap_metadata_before_package_calls(self):
        s=text('SearchAppChoices');part=s[s.index('fun candidates'):]
        self.assertLess(part.index('.sortedWith'),part.index('getLaunchIntentForPackage'))
        self.assertIn('Thread.currentThread().isInterrupted',part)
        self.assertIn('take(if (query == null) 8 else 56)',part)
if __name__=='__main__':unittest.main(verbosity=2)
