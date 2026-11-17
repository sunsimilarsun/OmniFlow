"""0.26.2 integration guards: source/manifest checks, NOT Android functional tests."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'apps/search/app/src/main/java/dev/omniflow/omniflow'
def source(name): return (SRC/(name+'.kt')).read_text(encoding='utf-8')
class SearchManagementSourceTest(unittest.TestCase):
    def test_backup_not_exported(self):
        manifest=ET.parse(ROOT/'apps/search/app/src/main/AndroidManifest.xml').getroot()
        a='{http://schemas.android.com/apk/res/android}'
        activity=next(x for x in manifest.find('application').findall('activity') if x.get(a+'name').endswith('.SearchBackupActivity'))
        self.assertEqual('false',activity.get(a+'exported'))
    def test_no_storage_or_root_permission_added(self):
        text=(ROOT/'apps/search/app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        for p in ['MANAGE_EXTERNAL_STORAGE','READ_EXTERNAL_STORAGE','WRITE_EXTERNAL_STORAGE','QUERY_ALL_PACKAGES']:
            self.assertNotIn('android:name="android.permission.'+p+'"',text)
    def test_picker_is_user_requested(self):
        s=source('SearchBackupActivity')
        self.assertIn('Intent.ACTION_OPEN_DOCUMENT',s);self.assertIn('Intent.ACTION_CREATE_DOCUMENT',s)
        self.assertIn('uri?.scheme != "content"',s);self.assertIn('picker != request',s)
    def test_import_read_does_not_write(self):
        s=source('SearchBackupActivity');p=s[s.index('private fun importFile'):s.index('private fun exportFile')]
        self.assertNotIn('SearchBackupStore.apply',p)
        self.assertIn('SearchBackupStore.decode',p)
    def test_confirmation_and_preview_identity(self):
        s=source('SearchBackupActivity')
        self.assertGreaterEqual(s.count('preview !== selected'),2)
        self.assertIn('.setPositiveButton("确认导入")',s)
    def test_large_sensitive_state_not_saved_to_bundle(self):
        s=source('SearchBackupActivity');p=s[s.index('override fun onSaveInstanceState'):s.index('private fun <T> read')]
        self.assertNotIn('putString',p);self.assertNotIn('putParcelable',p)
    def test_one_section_per_write(self):
        s=source('SearchBackupStore');p=s[s.index('fun apply('):]
        self.assertIn('when (preview.section)',p);self.assertNotIn('forEach',p)
    def test_default_full_identity_protected(self):
        s=source('SearchBackupStore');self.assertIn('oldId == newId',s)
        self.assertIn('oldDefault == newDefault',s)
        self.assertIn('before.firstOrNull { it.id == oldId }',s)
    def test_import_uses_existing_rule_validation(self):
        s=source('SearchBackupStore');self.assertIn('NativeRouteStore.decode(raw)',s)
        self.assertIn('NativeRouteStore.validateAll(plan.merged)',s)
    def test_no_imported_receipts(self):
        s=source('SearchBackupStore');self.assertIn('setOf("package", "id", "label")',s)
        self.assertNotIn('pin_receipts',s);self.assertNotIn('SearchPinnedShortcuts.pin(',s)
    def test_all_new_references_validated_before_write(self):
        s=source('NativeSystemShortcutStore');p=s[s.index('@Synchronized fun importReferences'):s.index('data class Audit')]
        self.assertIn('SearchImportPolicy.requireUnchanged(expected, current)',p)
        self.assertLess(p.index('NativeShortcutSearch.requireCurrent'),p.index('write(context'))
    def test_apps_import_compare_and_increment(self):
        s=source('SearchAppChoices');p=s[s.index('@Synchronized fun importChoices'):s.index('/** A hidden override')]
        self.assertIn('requireUnchanged(expected, current)',p);self.assertIn('revision++',p)
    def test_history_does_not_enable_from_backup(self):
        s=source('SearchHistoryStore');p=s[s.index('@Synchronized fun importRows'):s.index('@Synchronized fun record')]
        self.assertIn('require(current.enabled)',p);self.assertNotIn('enabled = true',p)
        self.assertIn('epoch = current.epoch + 1',p)
    def test_history_export_opt_in(self):
        self.assertIn('keys[it] != "history"',source('SearchBackupActivity'))
    def test_history_import_keeps_current_capacity(self):
        self.assertIn('historyImportAdditions',source('SearchHistoryStore'))
        self.assertIn('historyImportAdditions',source('SearchBackupStore'))
    def test_output_state_discarded_on_process_recreation(self):
        s=source('SearchBackupActivity');self.assertIn('output = retained?.output',s)
        self.assertIn('if (raw == null)',s)
    def test_partial_file_and_pending_write_warn_on_leave(self):
        s=source('SearchBackupActivity');self.assertIn('if (fileWriteInFlight)',s)
        self.assertIn('if (importInFlight)',s)
    def test_pin_audit_only_own_pins(self):
        s=source('SearchPinnedShortcuts');p=s[s.index('fun inspectOwnPins'):s.index('fun pin(context:')]
        self.assertIn('FLAG_MATCH_PINNED)',p);self.assertNotIn('PINNED_BY_ANY_LAUNCHER',p)
        self.assertNotIn('.orEmpty()',p);self.assertIn('require(values.size <= 2048)',p)
    def test_pin_repair_uses_fresh_whole_snapshot(self):
        s=source('NativeSystemShortcutStore');p=s[s.index('@Synchronized fun repair'):s.index('fun openAsync')]
        self.assertIn('require(latest == expected)',p)
        self.assertGreaterEqual(p.count('inspectOwnPins(context) == latest.observed'),2)
        self.assertNotIn('pinShortcuts(',p);self.assertNotIn('SearchPinnedShortcuts.pin(',p)
    def test_repair_preserves_unrelated_receipts(self):
        s=source('NativeSystemShortcutStore');self.assertIn('latest.pins + (key to observed.receipt)',s)
        self.assertIn('latest.pins - key',s)
    def test_audit_ui_is_reachable(self):
        s=source('SearchPersonalActivity');self.assertIn('navigate("audit")',s)
        self.assertIn('NativeSystemShortcutStore.repair',s)
    def test_query_evidence_after_permission_filter(self):
        s=source('SearchMainActivity');self.assertIn('SearchResultEvidence.contacts(permitted',s)
        self.assertIn('extraSearchFields = { listOfNotNull(it.packageName) + staticFields[it].orEmpty() +',s)
        self.assertIn('it.configuredRule?.let(SearchEntryCatalog::commonSearchFields).orEmpty()',s)
        self.assertLess(s.index('val permitted = merged.filter'), s.index('SearchResultEvidence.contacts(permitted'))
    def test_query_evidence_is_ephemeral(self):
        s=source('SearchResultEvidence')
        for bad in ['SharedPreferences','AtomicFile','Context','objectMap','persistent']:
            self.assertNotIn(bad,s)
        self.assertIn('distinct().size != 1',s)
    def test_phrases_do_not_join_fields(self):
        s=source('UnifiedSearchRanking');self.assertIn('fields.none { literal in it }',s)
        self.assertNotIn('fields.joinToString',s)
    def test_preview_failures_cannot_keep_previous_plan(self):
        s=source('SearchBackupActivity');p=s[s.index('private fun makePreview'):s.index('private fun confirmApply')]
        self.assertIn('preview = null',p)
    def test_no_unknown_format_silently_accepted(self):
        s=source('SearchBackupStore');self.assertIn('root.get("format") == FORMAT',s)
        self.assertIn('require(version is Int && version in 1..3)',s)
        self.assertIn('require(keys(root) == if (version == 1) setOf("format", "version", "createdAt", "sections")',s)
        self.assertIn('else setOf("format", "version", "createdAt", "sections", "assets"))',s)
        self.assertIn('if (version == 1) require(keys(sections).all { it in legacySections })',s)
    def test_checksum_not_used_instead_of_validation(self):
        s=source('SearchBackupStore');self.assertIn('sha(payload) == item.get("sha256")',s)
        self.assertIn('validate(section, payload)',s)
    def test_backup_link_wired(self):
        self.assertIn('SearchSettingsNavigation.backup(this)', source('SearchMainActivity'))
        navigation = source('SearchSettingsNavigation')
        self.assertIn('SearchBackupActivity::class.java', navigation)
        self.assertIn('Intent.FLAG_ACTIVITY_NEW_TASK', navigation)
        self.assertNotIn('addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)', navigation)
if __name__=='__main__':unittest.main(verbosity=2)
