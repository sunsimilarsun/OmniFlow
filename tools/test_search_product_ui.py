#!/usr/bin/env python3
"""Product UI 1.0 source/XML wiring checks. Not Android compilation or rendering."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'apps/search/app'
SRC = APP / 'src/main/java/dev/omniflow/omniflow'
NS = '{http://schemas.android.com/apk/res/android}'


class SearchProductUiTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding='utf-8')

    def test_version_advances_both_candidate_lines(self):
        build = (APP / 'build.gradle.kts').read_text(encoding='utf-8')
        self.assertGreaterEqual(int(re.search(r'versionCode\s*=\s*(\d+)', build).group(1)), 14)
        self.assertIn('applicationId = "dev.omniflow.search"', build)

    def test_one_public_activity_and_system_bound_services(self):
        root = ET.parse(APP / 'src/main/AndroidManifest.xml').getroot()
        activities = root.findall('./application/activity')
        self.assertEqual(len(activities), 6)
        self.assertEqual([a.get(NS+'name') for a in activities if a.get(NS+'exported') == 'true'],
                         ['dev.omniflow.omniflow.SearchMainActivity'])
        for service in root.findall('./application/service'):
            self.assertIn(service.get(NS+'permission'),
                          ['android.permission.BIND_VOICE_INTERACTION', 'android.permission.BIND_SPEECH_RECOGNITION'])
        self.assertEqual(len(root.findall('./application/service')), 3)

    def test_permissions_and_safe_page_unchanged(self):
        root = ET.parse(APP / 'src/main/AndroidManifest.xml').getroot()
        self.assertEqual({p.get(NS+'name') for p in root.findall('uses-permission')},
                         {'android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR'})
        pages = {a.get(NS+'name').split('.')[-1]: a for a in root.findall('./application/activity')}
        for name in ('SearchSettingsActivity', 'SearchCatalogActivity', 'SearchProductActivity'):
            self.assertEqual(pages[name].get(NS+'theme'), '@style/Theme.OmniFlowSearch.SafePage')
            self.assertEqual(pages[name].get(NS+'exported'), 'false')

    def test_new_entry_not_callback_resets_session(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('openSearchSession(intent)', main)
        on_resume = main.split('override fun onResume()', 1)[1].split('override fun onPause()', 1)[0]
        self.assertNotIn('openSearchSession', on_resume)
        self.assertIn('ConfigurationSearchState', main)
        self.assertIn('restoreConfigurationSearch(retained)', main)

    def test_recents_hides_only_own_current_task(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('it.taskInfo.id == taskId', main)
        self.assertIn('component?.packageName == packageName', main)
        self.assertIn('setExcludeFromRecents(true)', main)
        self.assertNotIn('finishAndRemoveTask', main)

    def test_keyboard_waits_for_preference_read_and_focus(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('!presentationLoaded', main)
        self.assertIn('!product.keyboard', main)
        self.assertIn('!hasWindowFocus()', main)
        self.assertIn('keyboardAttemptsRemaining = 3', main)
        self.assertGreaterEqual(main.count('presentationLoaded = false'), 3)
        self.assertIn('ui.removeCallbacks(showLaunchKeyboard)', main)

    def test_transparent_host_never_fullscreen_blurs(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('ColorDrawable(Color.TRANSPARENT)', main)
        self.assertIn('window.setDimAmount(0f)', main)
        self.assertEqual(re.findall(r'window\.setBackgroundBlurRadius\(([^)]+)\)', main), ['0'])
        self.assertNotIn('setBlurBehindRadius(', main)
        self.assertNotIn('palette.backdrop', main)
        self.assertIn('panel.glassSurfaces()', main)

    def test_measured_layout_not_fixed_result_offsets(self):
        panel = self.source('FloatingSearchPanel.kt')
        self.assertIn('body.addView(resultScroll, LinearLayout.LayoutParams(-1, 0, 1f))', panel)
        self.assertIn('body.addView(top, LinearLayout.LayoutParams(-1, -2))', panel)
        self.assertNotIn('setMargins(dp(9),dp(91)', panel)
        self.assertIn('SearchProductPolicy.RESULT_MIN_DP', panel)

    def test_default_icon_only_and_real_ime(self):
        panel = self.source('FloatingSearchPanel.kt')
        self.assertNotIn('surface.addView(sourceName)', panel)
        self.assertIn('默认搜索方式 $name，点击立即搜索', panel)
        self.assertIn('EditorInfo.IME_ACTION_SEARCH', panel)
        self.assertNotIn('QWERTYUIOP', panel)
        self.assertNotIn('wallpaper', panel.split('internal class', 1)[1])

    def test_dock_management_is_not_a_search_source(self):
        panel = self.source('FloatingSearchPanel.kt')
        self.assertIn('sourceTileWithIcon("管理", "plus", false', panel)
        self.assertIn('onTap = onConfigure', panel)
        self.assertIn('isSelected = false', panel)
        main = self.source('SearchMainActivity.kt')
        self.assertIn('sourceRules.filter { it.dockVisible }', main)
        self.assertIn('directTarget = true', main)
        paint = main.split('private fun paintSources()', 1)[1].split('private fun loadSourceIcon', 1)[0]
        self.assertNotIn('defaultRuleId =', paint)

    def test_scope_is_display_only_and_includes_static_entries(self):
        scope = self.source('SearchResultScope.kt')
        self.assertIn('"static_shortcut"', scope)
        self.assertNotIn('requestPermissions', scope)
        main = self.source('SearchMainActivity.kt')
        self.assertIn('SearchResultScope.accepts(resultScope, it.kind)', main)
        self.assertIn('lastPresented = PresentedResult', main)

    def test_saved_static_entries_still_use_safe_execution(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('NativeStaticShortcutStore.search', main)
        self.assertIn('NativeStaticShortcutStore.openAsync(this, hit)', main)
        self.assertIn('queryScopes.apps', main)
        self.assertIn('staticReadFailed', main)

    def test_landing_errors_are_isolated_and_visible(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('staticEntries.isFailure', main)
        self.assertIn('pickedEntries.isFailure', main)
        self.assertIn('landingProblems.forEach(panel::message)', main)
        self.assertIn('if (!appearance.scopes.apps)', main)

    def test_qualified_search_does_not_write_default(self):
        main = self.source('SearchMainActivity.kt')
        self.assertIn('SearchProductPolicy.qualified', main)
        self.assertIn('rows.map { it.second }.distinct().size == 1', main)
        execute = main.split('private fun executeRule(', 1)[1].split('private fun sourceGlyph', 1)[0]
        self.assertNotIn('defaultRuleId =', execute)
        self.assertIn('没有自动切换目标', execute)

    def test_real_settings_sections_and_no_fake_feature_switches(self):
        page = self.source('SearchProductActivity.kt')
        for method in ('settingsPage', 'appearancePage', 'launchPage', 'preferencesPage', 'diagnosticsPage'):
            self.assertIn('private fun ' + method, page)
        for key in ('setDefault', 'grant', 'startCapture', 'qrDecode'):
            self.assertNotIn('"模拟' + key + '"', page)
        main = self.source('SearchMainActivity.kt')
        menu = main.split('private fun showMenu()', 1)[1].split('private fun openProduct', 1)[0]
        for mock in ('识屏', '扫码', '搜索历史', '语音'):
            self.assertNotIn('SearchGlassMenu.Item("' + mock, menu)
        self.assertIn('panel.setAiVisible(false)', main)

    def test_presentation_preferences_do_not_replace_rule_store(self):
        store = self.source('SearchProductPreferencesStore.kt')
        self.assertIn('AtomicFile(', store)
        self.assertIn('atomic.finishWrite(output)', store)
        self.assertIn('atomic.failWrite(output)', store)
        self.assertIn('check(read(context) == next)', store)
        self.assertIn('readBytesBounded(4096)', store)
        self.assertNotIn('NativeRouteStore.save', store)
        self.assertNotIn('getString(KEY', store)

    def test_presentation_material_has_readable_fallback(self):
        policy = self.source('SearchProductPolicy.kt')
        self.assertIn('if (!blur) "highcontrast" else material', policy)
        ui = self.source('SearchProductUi.kt')
        self.assertIn('"#376e59"', ui)
        self.assertIn('"#edf4f4"', ui)
        for color in re.findall(r'"(#[A-Za-z0-9]+)"', ui):
            self.assertRegex(color, r'^#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$')

    def test_native_touch_and_font_contract(self):
        policy = self.source('SearchProductPolicy.kt')
        self.assertIn('TOUCH_DP = 48', policy)
        panel = self.source('FloatingSearchPanel.kt')
        self.assertIn('product.textScale', panel)
        self.assertIn('LinearLayout.LayoutParams(dp(48), dp(48))', panel)
        self.assertIn('dp(SearchProductPolicy.RESULT_GAP_DP)', panel)

    def test_catalog_has_real_source_filters_and_states(self):
        catalog = self.source('SearchCatalogActivity.kt')
        for value in ('"static" to "静态声明"', '"protocol" to "搜索协议"', '"builtin" to "适配库"'):
            self.assertIn(value, catalog)
        self.assertIn('SearchProductPolicy.origin(entry.staticRef != null, entry.kind.name)', catalog)
        self.assertIn('待验证 · 请确认是否到达目标功能', catalog)
        self.assertIn('不是功能直达数量', catalog)

    def test_catalog_cancellation_and_pagination(self):
        catalog = self.source('SearchCatalogActivity.kt')
        self.assertIn('private fun stopScan()', catalog)
        self.assertIn('scanSignal?.cancel()', catalog)
        self.assertIn('scanTask?.cancel(true)', catalog)
        self.assertIn('current != generation', catalog)
        self.assertIn('SearchAccessPolicy.page(filtered, page)', catalog)
        self.assertNotIn('filtered.take(80)', catalog)
        self.assertIn('ui.postDelayed(it, 140L)', catalog)

    def test_catalog_trial_is_not_a_success_claim(self):
        catalog = self.source('SearchCatalogActivity.kt')
        self.assertIn('pendingStaticRef?.fingerprint != ref.fingerprint', catalog)
        self.assertIn('hasWindowFocus()', catalog)
        self.assertIn('"正常，添加"', catalog)
        self.assertIn('saveConfirmed', catalog)

    def test_directory_preserves_static_management(self):
        page = self.source('SearchShortcutsActivity.kt')
        for value in ('NativeStaticShortcutStore.remove', 'NativeStaticShortcutStore.openAsync',
                      'registerCallback', 'unregisterCallback', 'signal?.cancel()',
                      'OmniUiPreferences.read(applicationContext).scopes.apps'):
            self.assertIn(value, page)

    def test_diagnostic_export_contains_no_personal_payload(self):
        page = self.source('SearchProductActivity.kt')
        summary = page.split('val summary = ', 1)[1].split('setPrimaryClip', 1)[0]
        self.assertIn('queries_included=false', summary)
        self.assertNotIn('panel.input', summary)
        self.assertNotIn('urlTemplate', summary)
        self.assertNotIn('problem.message', summary)

    def test_no_demo_fixture_data_embedded(self):
        for name in ('SearchProductActivity.kt', 'SearchProductUi.kt', 'FloatingSearchPanel.kt',
                     'SearchMainActivity.kt', 'SearchCatalogActivity.kt'):
            code = self.source(name)
            for fixture in ('138 0000 0001', 'com.example.reader', '林晓', '产品设计评审'):
                self.assertNotIn(fixture, code, name)


if __name__ == '__main__':
    unittest.main()
