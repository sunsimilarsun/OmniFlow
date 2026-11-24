#!/usr/bin/env python3
"""Native Product UI source/XML checks; NOT Android build or visual/device tests."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'apps/search/app/src/main'
SRC = APP / 'java/dev/omniflow/omniflow'
NS = '{http://schemas.android.com/apk/res/android}'

class ProductUiSourceTest(unittest.TestCase):
    def code(self, name): return (SRC / name).read_text(encoding='utf-8')
    def contains(self, name, *tokens):
        text = self.code(name)
        for token in tokens: self.assertIn(token, text, name + ': ' + token)

    def test_private_product_activity(self):
        root = ET.parse(APP / 'AndroidManifest.xml').getroot()
        activities = root.findall('./application/activity')
        required = {'SearchPersonalActivity', 'SearchBackupActivity', 'SearchSettingsHubActivity', 'SearchIconSettingsActivity', 'SearchAppearanceEditorActivity'}
        self.assertTrue(required <= {a.get(NS+'name').split('.')[-1] for a in activities})
        self.assertTrue(all(a.get(NS+'exported') == 'false' for a in activities if a.get(NS+'name').split('.')[-1] in required))
        product = next(a for a in activities if a.get(NS+'name').endswith('SearchProductActivity'))
        self.assertEqual(product.get(NS+'exported'), 'false')
        self.assertEqual(product.get(NS+'theme'), '@style/Theme.OmniFlowSearch.SafePage')
        self.assertEqual(sum(a.get(NS+'exported') == 'true' for a in activities), 1)
    def test_service_guards_preserved(self):
        services = ET.parse(APP/'AndroidManifest.xml').findall('./application/service')
        self.assertCountEqual([s.get(NS+'permission') for s in services], [
            'android.permission.BIND_VOICE_INTERACTION', 'android.permission.BIND_VOICE_INTERACTION',
            'android.permission.BIND_SPEECH_RECOGNITION', 'android.permission.BIND_ACCESSIBILITY_SERVICE'])
    def test_minimal_runtime_permissions(self):
        permissions = {p.get(NS+'name') for p in ET.parse(APP/'AndroidManifest.xml').findall('uses-permission')}
        self.assertEqual(permissions, {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR', 'android.permission.CAMERA'})
    def test_new_session_task_flags_preserved(self):
        main=next(a for a in ET.parse(APP/'AndroidManifest.xml').findall('./application/activity') if a.get(NS+'name').endswith('SearchMainActivity'))
        for key,value in {'launchMode':'singleTask','excludeFromRecents':'true','clearTaskOnLaunch':'true'}.items(): self.assertEqual(main.get(NS+key),value)
    def test_new_entry_and_configuration_separated(self):
        self.contains('SearchMainActivity.kt', 'openSearchSession(intent)', 'restoreConfigurationSearch(retained)', 'onRetainNonConfigurationInstance', 'hideCurrentTaskFromRecents()')
        resume=self.code('SearchMainActivity.kt').split('override fun onResume()')[1].split('override fun onPause()')[0]
        self.assertNotIn('openSearchSession',resume)
    def test_keyboard_reads_actual_preference_before_show(self):
        self.contains('SearchMainActivity.kt','!preferencesLoaded || !displayOptions.keyboard', 'hasWindowFocus()', 'keyboardAttemptsRemaining', 'ui.postDelayed(showLaunchKeyboard, 80L)')
    def test_transparent_host_no_full_window_blur(self):
        self.contains('SearchMainActivity.kt','ColorDrawable(Color.TRANSPARENT)', 'window.setBackgroundBlurRadius(0)', 'panel.glassSurfaces()')
        self.assertNotIn('palette.backdrop',self.code('SearchMainActivity.kt'))
    def test_local_glass_surfaces_not_entire_layout(self):
        self.contains('FloatingSearchPanel.kt','fun glassSurfaces()', 'surface, dock', 'glass_result')
        text=self.code('FloatingSearchPanel.kt').split('fun glassSurfaces()')[1].split('init {')[0]
        self.assertNotIn('listOf<View>(column',text)
    def test_native_not_html_runtime(self):
        for name in ['SearchProductActivity.kt','FloatingSearchPanel.kt','SearchProductStyle.kt']:
            text=self.code(name)
            self.assertNotIn('android.webkit.WebView',text)
            self.assertNotIn('loadDataWithBaseURL',text)
    def test_no_demo_contacts_or_sample_success(self):
        for name in ['SearchProductActivity.kt','FloatingSearchPanel.kt','SearchEntryPresentation.kt','SearchCatalogActivity.kt']:
            text=self.code(name)
            for sample in ['13800000001','林晓','com.example.reader','模拟授权返回']:
                self.assertNotIn(sample,text)
    def test_source_has_no_selected_dock_state(self):
        self.contains('SearchMainActivity.kt','selected = false', 'directTarget = true')
        self.contains('FloatingSearchPanel.kt', 'isSelected = false')
    def test_manage_affordance_not_a_search_source(self):
        self.contains('FloatingSearchPanel.kt','dock.addView(manage', 'setOnClickListener { onConfigure() }')
        self.assertNotIn('sources.addView(manage',self.code('FloatingSearchPanel.kt'))
    def test_permissions_reachable_from_menu_without_helper_row(self):
        panel = self.code('FloatingSearchPanel.kt')
        self.assertNotIn('setPermissionsAction', panel)
        self.assertNotIn('范围与权限', panel)
        self.contains('SearchMainActivity.kt', 'SearchGlassMenu.Item("权限与能力"', 'openAccessModes()', '"permissions"')
    def test_layout_uses_weight_and_minimum_touch_sizes(self):
        self.contains('FloatingSearchPanel.kt','LinearLayout.LayoutParams(-1, 0, 1f)', 'minimumHeight = dp(48)', 'minimumHeight=dp(68)' if 'minimumHeight=dp(68)' in self.code('FloatingSearchPanel.kt') else 'minimumHeight = dp(68)')
    def test_real_three_store_projection(self):
        self.contains('SearchEntryPresentation.kt','NativeRouteStore.loadAll', 'NativePickedShortcutStore.load', 'NativeStaticShortcutStore.load')
    def test_namespaced_identity_and_paged_sources(self):
        self.contains('SearchEntryPresentation.kt','SearchProductPolicy.routeKey','SearchProductPolicy.pickedKey','SearchProductPolicy.staticKey')
        self.contains('SearchProductActivity.kt','SearchProductPolicy.pageStart','SearchProductPolicy.PAGE_SIZE')
    def test_compare_before_write_no_stale_list_save(self):
        self.contains('SearchEntryPresentation.kt','NativeRouteStore.update(context)', '== expected', 'latest == expectedOrder', 'row.picked.id, row.picked')
        self.assertNotIn('NativeRouteStore.save(context',self.code('SearchEntryPresentation.kt'))
    def test_default_frozen_before_edit_remove_reorder(self):
        self.assertEqual(self.code('SearchEntryPresentation.kt').count('preserveImplicitDefault(context, latest)'),3)
        self.contains('SearchEntryPresentation.kt','SearchProductPolicy.preservedDefault', 'NativeRouteStore.validateAll(updated)')
    def test_device_references_not_editable_arbitrary_intents(self):
        self.contains('SearchEntryPresentation.kt','NativeStaticShortcutStore.remove(context, row.staticRef)')
        self.contains('SearchProductActivity.kt','NativeStaticShortcutStore.openAsync', 'NativeLocalSearch.openAsync', 'NativeRouteDispatch.execute')
    def test_dirty_editor_has_discard_confirmation(self):
        self.contains('SearchProductActivity.kt','private fun discardEditor', '放弃未保存修改', 'requestClose = ::discardEditor', 'setCanceledOnTouchOutside(false)', 'syncDraft()')
        self.contains('SearchProductStyle.kt','override fun cancel()', 'else requestClose(this)', 'dialog.cancel()')
    def test_editor_fields_survive_configuration(self):
        self.contains('SearchProductActivity.kt','editor_seed', 'editor_expected', 'editor_name', 'editor_alias', 'editor_template', 'onSaveInstanceState')
    def test_display_settings_separate_from_data_authorities(self):
        self.contains('SearchDisplayOptions.kt','search_product_display_v1', 'write_nonce', '.commit()', 'SearchProductPolicy.fontScale', 'SearchProductPolicy.material')
        self.assertNotIn('defaultRuleId',self.code('SearchDisplayOptions.kt'))
    def test_show_actual_permissions_not_simulated(self):
        self.contains('SearchAccessActivity.kt','checkSelfPermission', 'requestPermissions(',
                      'onRequestPermissionsResult', 'permissionGranted(key)')
        product = self.code('SearchProductActivity.kt')
        self.assertNotIn('requestPermissions(', product)
        self.assertNotIn('private fun permissions(', product)
        self.assertIn('redirectedPermissions = true', product)
        self.assertIn('SearchSettingsNavigation.access(this)', product)
    def test_preserve_advanced_edit_recovery(self):
        self.contains('SearchProductActivity.kt','SearchSettingsActivity::class.java','高级规则管理')
        self.contains('SearchSettingsActivity.kt','exportCorruptBackup()', '复制此前隔离的损坏规则备份')
    def test_no_fake_full_completion_status(self):
        self.contains('SearchEntryPresentation.kt','配置有效 · 实际功能待验证')
        self.contains('SearchProductActivity.kt','发现、系统接收请求与用户确认功能到达是不同状态。', 'SearchSettingsNavigation.backup(this)')
        self.contains('SearchSettingsNavigation.kt','if (page == "data") { backup(context); return }')
        self.assertNotIn('差异预览、配置合并和删除撤销尚未接入此页面', self.code('SearchProductActivity.kt'))
    def test_scan_cancellable_without_fake_percent(self):
        self.contains('SearchCatalogActivity.kt','isIndeterminate = true', 'cancelScan()', 'scanSignal?.cancel()', 'generation++', '已载入候选保留')
        self.assertNotIn('scanProgress +',self.code('SearchCatalogActivity.kt'))
    def test_catalog_preserves_static_test_confirmation(self):
        self.contains('SearchCatalogActivity.kt','pendingStaticRef', 'entry.requiresTest', 'showTestResult()', 'NativeStaticShortcuts.prepare', '正常，添加')
    def test_catalog_filters_origin_and_keeps_counts_honest(self):
        self.contains('SearchCatalogActivity.kt','SearchProductPolicy.origins', '静态声明', 'SearchAccessPolicy.page', '不是功能直达数量', 'showTechnical')
    def test_catalog_small_viewport_and_real_icons(self):
        self.contains('SearchCatalogActivity.kt','addOnLayoutChangeListener', 'compact', 'NativeSearchIconResolver.load')
    def test_static_results_still_filtered_and_deduplicated(self):
        self.contains('SearchResultScope.kt','"static_shortcut"')
        self.contains('SearchMainActivity.kt','SearchStaticShortcutQuery.search', '"static_shortcut" -> "shortcut:"', 'staticReadFailed')
    def test_safe_background_writes_and_foreground_launch(self):
        self.contains('SearchProductActivity.kt','worker.shutdown()', 'if (!resumed || epoch != generation', 'NativeRouteStore.resolve', 'if (busy || isFinishing || isDestroyed) return')
    def test_version_advances_both_parents(self):
        gradle=(ROOT/'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        version = re.search(r'versionCode\s*=\s*(\d+)', gradle)
        self.assertIsNotNone(version)
        self.assertGreaterEqual(int(version.group(1)), 14)
        self.assertRegex(gradle, r'versionName = "\d+\.\d+\.\d+(?:-[\w.]+)?"')

if __name__ == '__main__': unittest.main()
