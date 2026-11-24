#!/usr/bin/env python3
"""Source integration guards, not Android runtime tests. Pure parser tests use the Kotlin runner."""
from pathlib import Path
import unittest
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "apps/search/app/src/main/java/dev/omniflow/omniflow"


class StaticShortcutIntegrationTest(unittest.TestCase):
    def read(self, filename):
        return (SRC / filename).read_text(encoding="utf-8")

    def test_public_metadata_path(self):
        code = self.read("NativeStaticShortcuts.kt")
        for value in ('"android.app.shortcuts"', 'PackageManager.GET_META_DATA',
                      'getResourcesForApplication', 'loadXmlMetaData', 'parser.close()'):
            self.assertIn(value, code)
        self.assertNotIn("AssetManager::class", code)
        self.assertNotIn("createPackageContext", code)

    def test_no_elevated_backend_or_private_files(self):
        code = self.read("NativeStaticShortcuts.kt")
        for token in ('ProcessBuilder(', 'hasShortcutHostPermission', 'getShortcuts(',
                      'Shizuku.', '/data/data/', 'DexClassLoader', 'Runtime.getRuntime'):
            self.assertNotIn(token, code)
        root = ET.parse(ROOT / "apps/search/app/src/main/AndroidManifest.xml").getroot()
        ns = '{http://schemas.android.com/apk/res/android}'
        self.assertEqual({p.get(ns + 'name') for p in root.findall('uses-permission')},
            {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR', 'android.permission.CAMERA'})

    def test_scan_does_not_start_activities(self):
        code = self.read("NativeStaticShortcuts.kt")
        scan = code[code.index('fun scan('):code.index('private fun readDefinitions')]
        self.assertNotIn('startActivity', scan)
        self.assertNotIn('startActivities', scan)
        self.assertIn('prepareIntents', scan)

    def test_all_stack_elements_validated_before_launch(self):
        code = self.read("NativeStaticShortcuts.kt")
        self.assertIn('definition.intents.map', code)
        self.assertIn('prepared.intents.forEach', code)
        self.assertIn('activity.startActivities', code)
        self.assertIn('FLAG_ACTIVITY_CLEAR_TASK', code)
        self.assertIn('FLAG_ACTIVITY_NEW_TASK', code)

    def test_typed_extras_not_flattened_to_strings(self):
        code = self.read("NativeStaticShortcuts.kt")
        self.assertIn('resources.parseBundleExtra', code)
        for kind in ('Value.Text', 'Value.Bool', 'Value.Integer', 'Value.Decimal'):
            self.assertIn(kind, code)
        self.assertIn('setDataAndType', code)

    def test_identity_covers_signed_app_and_resolved_targets(self):
        code = self.read("NativeStaticShortcuts.kt")
        for token in ('GET_SIGNING_CERTIFICATES', 'apkContentsSigners', 'lastUpdateTime',
                      'boundFingerprint', 'flattenToString()', 'packageStamp(activity'):
            self.assertIn(token, code)

    def test_export_enablement_and_permissions_checked(self):
        code = self.read("NativeStaticShortcuts.kt")
        for token in ('info.exported', 'getComponentEnabledSetting',
                      'getApplicationEnabledSetting', 'checkSelfPermission',
                      'matches.size == 1', 'component.packageName == owner'):
            self.assertIn(token, code)

    def test_no_intent_uri_deserialization_in_reference_store(self):
        code = self.read("NativeStaticShortcutStore.kt")
        self.assertNotIn('Intent.parseUri', code)
        self.assertNotIn('toUri(', code)
        self.assertIn('decode(raw)', code)
        self.assertIn('fingerprint', code)
        self.assertIn('MAX_BYTES', code)

    def test_explicit_confirmation_before_save(self):
        code = self.read('SearchCatalogActivity.kt')
        self.assertIn('launchStaticTrial', code)
        self.assertIn('saveConfirmed', code)
        self.assertIn('pendingTestId != entry.key', code)
        self.assertIn('pendingStaticRef?.fingerprint != ref.fingerprint', code)
        self.assertIn('"正常，添加"', code)

    def test_no_changed_selection_retargeting(self):
        code = self.read('NativeStaticShortcutStore.kt')
        self.assertIn('ref.fingerprint == item.contentId', code)
        self.assertIn('ref.label == item.title', code)
        self.assertIn('epoch == revision', code)
        self.assertIn('sameSelection(old, expected)', code)

    def test_catalog_same_category_and_pagination(self):
        code = self.read('SearchCatalogActivity.kt')
        self.assertIn('3 -> entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION', code)
        self.assertIn('SearchAccessPolicy.page(filtered, page)', code)
        self.assertNotIn('filtered.take(80)', code)
        self.assertIn('普通权限可试运行', code)
        self.assertIn('不是功能直达数量', code)
        self.assertIn('staticReadProblem', code)

    def test_catalog_data_preserves_reference_and_legacy_rules(self):
        code = self.read('SearchEntryCatalog.kt')
        self.assertIn('NativeStaticShortcuts.scan', code)
        self.assertIn('staticRef = ref', code)
        self.assertIn('require(entry.staticRef == null)', code)
        self.assertIn('"alipay-scan"', code)
        self.assertIn('NativeAppSearchDiscovery.discover', code)

    def test_saved_selection_search_and_scope(self):
        code = self.read('SearchMainActivity.kt')
        self.assertIn('SearchStaticShortcutQuery.search', code)
        self.assertIn('NativeStaticShortcutStore.load(context)', self.read('SearchStaticShortcutQuery.kt'))
        self.assertIn('queryScopes.apps', code)
        self.assertIn('staticReadFailed', code)
        self.assertIn('NativeStaticShortcutStore.openAsync(this, hit,', code)
        self.assertIn('{ currentResult(raw, queryGeneration) && session == sessionGeneration }', code)
        self.assertIn('"static_shortcut" -> "shortcut:"', code)

    def test_full_directory_has_management_and_deduplication(self):
        code = self.read('SearchShortcutDirectory.kt')
        self.assertIn('NativeStaticShortcutStore.load', code)
        self.assertIn('systemIndex', code)
        self.assertIn('staticRef = ref', code)
        ui = self.read('SearchShortcutsActivity.kt')
        self.assertIn('removeStatic', ui)
        self.assertIn('NativeStaticShortcutStore.remove', ui)
        self.assertIn('NativeStaticShortcutStore.openAsync', ui)

    def test_async_cancellation_and_foreground_gate(self):
        code = self.read('SearchCatalogActivity.kt')
        self.assertIn('scanSignal?.cancel()', code)
        self.assertIn('scanTask?.cancel(true)', code)
        self.assertIn('generation != epoch', code)
        self.assertIn('NativeStaticShortcuts.launch(this, prepared, resumed && generation == epoch)', code)
        store = self.read('NativeStaticShortcutStore.kt')
        launch_guard = store.split('NativeStaticShortcuts.launchInSession(activity, prepared) {', 1)[1].split('}', 1)[0]
        for guard in ('epoch == revision', 'decoded.isCurrent(source)', 'isCurrentSession()'):
            self.assertIn(guard, launch_guard)
        self.assertIn('currentSession() && SearchShortcutHost.isVisible(activity)', self.read('NativeStaticShortcuts.kt'))
        visible = self.read('SearchShortcutHost.kt')
        for guard in ('!activity.isFinishing', '!activity.isDestroyed', 'isAttachedToWindow',
                      'decor.isShown', 'decor.windowToken != null'):
            self.assertIn(guard, visible)
        self.assertNotIn('hasWindowFocus()', visible + self.read('NativeStaticShortcutStore.kt') + code)

    def test_limits_are_reported(self):
        code = self.read('NativeStaticShortcuts.kt')
        for name in ('MAX_LAUNCHERS', 'MAX_SCAN_ROWS', 'truncated', 'warnings', 'checkpoint'):
            self.assertIn(name, code)
        self.assertIn('MAX_XML_EVENTS', self.read('StaticShortcutXml.kt'))

    def test_no_decompiled_competitor_code_or_assets(self):
        for path in SRC.glob('*StaticShortcut*.kt'):
            code = path.read_text(encoding='utf-8')
            for token in ('com.jwg', 'AutomatePerformer', 'BuiltInShortcuts', 's5.'):
                self.assertNotIn(token, code)

    def test_version(self):
        code = (ROOT / 'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)', code).group(1)), 14)
        self.assertRegex(code, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == '__main__':
    unittest.main()
