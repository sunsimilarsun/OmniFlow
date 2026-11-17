"""Targeted source/schema guards; these do not replace Android runtime tests."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'apps/search/app/src/main/java/dev/omniflow/omniflow'
ANDROID = '{http://schemas.android.com/apk/res/android}'

def text(name):
    return (SRC / name).read_text(encoding='utf-8')

class SearchCoreCompletionSourceTest(unittest.TestCase):
    def test_private_personal_activity(self):
        root = ET.parse(ROOT / 'apps/search/app/src/main/AndroidManifest.xml').getroot()
        item = next(x for x in root.findall('./application/activity') if x.get(ANDROID+'name','').endswith('.SearchPersonalActivity'))
        self.assertEqual('false', item.get(ANDROID+'exported'))
        self.assertEqual('@style/Theme.OmniFlowSearch.SafePage', item.get(ANDROID+'theme'))

    def test_no_added_dangerous_permissions(self):
        root = ET.parse(ROOT / 'apps/search/app/src/main/AndroidManifest.xml').getroot()
        self.assertEqual({'android.permission.READ_CONTACTS','android.permission.READ_CALENDAR', 'android.permission.CAMERA'},
                         {x.get(ANDROID+'name') for x in root.findall('uses-permission')})
        self.assertEqual('false', root.find('application').get(ANDROID+'allowBackup'))
        self.assertNotIn('android.intent.category.HOME', ET.tostring(root, encoding='unicode'))

    def test_root_constant_command(self):
        value=text('SearchRootProbe.kt')
        self.assertIn('ProcessBuilder("su", "-c", "id -u")',value)
        self.assertNotIn('Runtime.getRuntime().exec',value)
        self.assertIn('output.value.get().trim() == "0"',value)

    def test_root_bounded_and_cancelled(self):
        value=text('SearchRootProbe.kt')
        for item in ['OUTPUT_LIMIT = 1024','Thread.currentThread().isInterrupted','Status.TIMEOUT','it.destroy()']:
            self.assertIn(item,value)

    def test_assistant_uses_system_role(self):
        value=text('SearchAssistantAccess.kt')
        self.assertIn('createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)',value)
        self.assertNotIn('Settings.Secure.put',value)
        self.assertIn('hasShortcutHostPermission()',value)

    def test_explicit_access_buttons(self):
        value=text('SearchAccessActivity.kt')
        self.assertIn('获取助手权限',value)
        self.assertIn('获取 / 验证 Root 权限',value)
        self.assertIn('verifyAfterManager',value)
        self.assertIn('当前没有 Root 搜索后端',value)
        self.assertIn('高级诊断 · Root',value)

    def test_no_automatic_root_on_every_resume(self):
        value=text('SearchAccessActivity.kt')
        resume=value[value.index('override fun onResume()'):value.index('override fun onPause()')]
        self.assertIn('if (verifyAfterManager)',resume)
        self.assertIn('verifyAfterManager = false',resume)

    def test_pin_is_separate_from_bookmark(self):
        value=text('NativeSystemShortcutStore.kt')
        save=value[value.index('@Synchronized fun save'):value.index('@Synchronized fun pin')]
        self.assertNotIn('SearchPinnedShortcuts.pin(',save)
        self.assertIn('SearchPinnedShortcuts.pin(context, ref)',value)

    def test_pin_preserves_siblings(self):
        value=text('SearchPinnedShortcuts.kt')
        self.assertIn('SearchPinPolicy.withTarget(before, ref.id)',value)
        self.assertIn('SearchPinPolicy.requireExactReceipt(desired.toSet(), confirmed)',value)
        self.assertIn('.setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)',value)
        self.assertNotIn('FLAG_MATCH_PINNED_BY_ANY_LAUNCHER',value)

    def test_receipt_and_final_platform_enforcement(self):
        value=text('SearchPinnedShortcuts.kt')
        self.assertIn('identity(context, ref.owner) == receipt',value)
        self.assertIn('startShortcut(ref.owner, ref.id',value)
        self.assertIn('catch (error: SecurityException)',value)
        self.assertNotIn('su',value.split('/**')[0])

    def test_pin_session_guards_kept(self):
        value=text('NativeSystemShortcutStore.kt')
        self.assertIn('epoch == revision && isCurrentSession() && SearchShortcutHost.isVisible(activity)',value)
        self.assertIn('if (proof == null) NativeShortcutSearch.requireCurrent',value)

    def test_remove_does_not_unpin_implicitly(self):
        value=text('NativeSystemShortcutStore.kt')
        remove=value[value.index('@Synchronized fun remove'):value.index('fun openAsync')]
        self.assertNotIn('SearchPinnedShortcuts.unpin',remove)

    def test_history_optin_and_epoch(self):
        value=text('SearchHistoryStore.kt')
        self.assertIn('enabled: Boolean = false',value)
        self.assertIn('SearchPersonalPolicy.acceptHistoryWrite(current.enabled, current.epoch, ticket.epoch)',value)
        self.assertIn('current.epoch + 1',value)

    def test_atomic_storage_readback(self):
        value=text('SearchAtomicFile.kt')
        for item in ['AtomicFile','finishWrite','failWrite','Looper.getMainLooper()']:
            self.assertIn(item,value)
        self.assertRegex(value,r'read\(context, name\)\s*==\s*text')

    def test_preference_cas_and_stale_launch(self):
        value=text('SearchAppChoices.kt')
        self.assertIn('SearchPersonalPolicy.applyChoice(current, expected, choice)',value)
        self.assertIn('require(load(app)[item.packageName]?.hidden != true)',value)
        self.assertIn('revision == expectedRevision',value)

    def test_main_reuses_real_dispatch(self):
        value=text('SearchMainActivity.kt')
        self.assertIn('SearchAppChoices.openAsync(this, hit',value)
        self.assertIn('NativeSystemShortcutStore.openAsync',value)
        self.assertIn('NativeStaticShortcutStore.openAsync',value)
        self.assertIn('NativeRouteDispatch.execute',value)

    def test_history_not_recorded_per_keystroke(self):
        value=text('SearchMainActivity.kt')
        query=value[value.index('private fun scheduleSearch'):value.index('private fun sourceAliases')]
        self.assertNotIn('rememberQuery(',query)
        self.assertIn('hit.kind !in setOf("contact", "calendar")',value)

    def test_history_refill_not_submit(self):
        value=text('SearchPersonalActivity.kt')
        self.assertIn('填入搜索框，不自动搜索',value)
        self.assertIn('setResult(RESULT_OK, Intent().putExtra("query", row.query))',value)

    def test_query_no_silent_four_term_cap(self):
        value=text('SearchMainActivity.kt')
        self.assertNotIn('parsed.terms.distinct().take(4)',value)
        self.assertIn('parsed.error',value)

    def test_local_token_limit_does_not_block_explicit_external_query(self):
        value=text('SearchMainActivity.kt')
        execute=value[value.index('private fun executeRule'):value.index('private fun sourceGlyph')]
        self.assertNotIn('SearchQueryParser.parse(input).error',execute)
        self.assertIn('NativeRouteStore.resolve(input, rule',execute)

    def test_real_icons_are_bounded(self):
        value=text('SearchShortcutIcons.kt')
        self.assertIn('LruCache',value)
        self.assertIn('ArrayBlockingQueue<Runnable>(16)',value)
        self.assertIn('hasShortcutHostPermission()',value)
        self.assertIn('getShortcutIconDrawable',value)
        self.assertNotIn('SearchAsyncWorker.submit',value)

    def test_editor_drafts_and_private_actions(self):
        value=text('SearchPersonalActivity.kt')
        for item in ['onSaveInstanceState','放弃未保存修改','expected','WindowInsets.Type.ime()', 'OnBackInvokedCallback']:
            self.assertIn(item,value)
        self.assertNotIn('ACTION_CALL',value)

    def test_only_reviewed_offline_qr_runtime_dependency(self):
        value=(ROOT/'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)',value).group(1)), 20)
        self.assertRegex(value, r'versionName\s*=\s*"0\.26\.[0-9]+-dev"')
        self.assertIn('isMinifyEnabled = true',value)
        self.assertEqual([line.strip() for line in value.splitlines()
            if re.match(r"^\s*(?:implementation|api|runtimeOnly)\s*\(", line)],
            ['implementation("com.google.zxing:core:3.5.4")'])

if __name__ == '__main__':
    unittest.main()
