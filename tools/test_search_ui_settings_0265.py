"""Search 0.26.5 UI, entry, icon and API guards. Source/XML checks, NOT Android/Lint tests."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app/src/main"
SRC = APP / "java/dev/omniflow/omniflow"
NS = "{http://schemas.android.com/apk/res/android}"

def text(name): return (SRC / (name + ".kt")).read_text(encoding="utf-8")
def method(code, name):
    found = re.search(r"\bfun\s+" + re.escape(name) + r"\(", code)
    if not found: raise AssertionError("Method not found: " + name)
    end = re.search(r"\n    (?:@[^\n]+\n    )*(?:(?:private|internal|override|@Synchronized)\s+)*fun\s", code[found.end():])
    return code[found.start():] if not end else code[found.start():found.end()+end.start()]

class SearchUiSettingsSourceTest(unittest.TestCase):
    def test_categories_are_individual_surfaces(self):
        panel = text("FloatingSearchPanel")
        self.assertIn("scopeTabs.setSeparateGlass(true)", panel)
        self.assertIn("scopeTabs.glassSurfaces()", method(panel, "glassSurfaces"))
        self.assertNotIn("scopeSurface.background = style.glass", panel)
        self.assertIn("scopeSurface.setBackgroundColor(Color.TRANSPARENT)", panel)
        self.assertNotIn("surface, dock, scopeSurface", method(panel, "glassSurfaces"))
    def test_tabs_keep_text_underline_and_gap(self):
        code = text("SearchLineTabs")
        for item in ["dp(6)", "style.glass(12, blurred)", "canvas.drawRoundRect", "minimumHeight = dp(48)"]:
            self.assertIn(item, code)
        self.assertNotIn("removeAllViews", code)
    def test_search_surface_has_no_permission_actions(self):
        panel = text("FloatingSearchPanel")
        for removed in ["permissionRow", "assistantButton", "rootButton", "setPermissionActions"]:
            self.assertNotIn(removed, panel)
        main = text("SearchMainActivity")
        self.assertNotIn("setPermissionActions", main)
        self.assertNotIn("requestPermissions(", main)
        self.assertNotIn("SearchRootProbe.verify()", main)
    def test_navigation_never_requests_privileges(self):
        code = text("SearchSettingsNavigation")
        self.assertIn('putExtra("focus_permission", focus)', code)
        self.assertNotIn("SearchAssistantAccess.request", code)
        self.assertNotIn("SearchRootProbe", code)
    def test_permissions_have_one_owner_and_one_hub_entry(self):
        hub = text("SearchSettingsHubActivity")
        self.assertEqual(1, hub.count('action("权限与能力", p)'))
        self.assertIn('SearchSettingsNavigation.access(this)', hub)
        self.assertNotIn('SearchSettingsNavigation.requestAccess', hub)
        self.assertNotIn('product(this, "permissions")', hub)
        product = text("SearchProductActivity")
        self.assertNotIn('private fun permissions(', product)
        self.assertNotIn('requestPermissions(', product)
        redirect = method(product, "onCreate").split('if (requestedPage == "permissions" || requestedPage == "data")', 1)[1].split('page = requestedPage', 1)[0]
        self.assertIn('SearchSettingsNavigation.access(this)', redirect)
        self.assertIn('permissions_redirected', redirect)
        self.assertIn('finish()', redirect)
        self.assertNotIn('request_permission', redirect)
        self.assertIn('if (page == "permissions") { access(context); return }', text("SearchSettingsNavigation"))
    def test_focus_extra_does_not_authorize(self):
        new_intent = method(text("SearchAccessActivity"), "onNewIntent")
        self.assertIn("focus_permission", new_intent)
        statements = "\n".join(line.split("//")[0] for line in new_intent.splitlines())
        self.assertNotIn("requestAssistant()", statements)
        self.assertNotIn("startRootVerification()", statements)
    def test_settings_private_and_task_separated(self):
        root = ET.parse(APP / "AndroidManifest.xml").getroot()
        activities = {x.get(NS+"name").split(".")[-1]: x for x in root.findall("application/activity")}
        self.assertEqual(set(activities), {"SearchMainActivity", "SearchSettingsActivity", "SearchCatalogActivity",
            "SearchPageSetupActivity",
            "SearchAccessActivity", "SearchShortcutsActivity", "SearchProductActivity", "SearchPersonalActivity",
            "SearchBackupActivity", "SearchSettingsHubActivity", "SearchIconSettingsActivity", "SearchAppearanceEditorActivity",
            "SearchQuickActionsActivity", "SearchAdvancedActionsActivity", "SearchQrActivity", "SearchTextSelectionActivity"})
        for name, item in activities.items():
            if name == "SearchMainActivity":
                self.assertEqual(item.get(NS+"excludeFromRecents"), "true")
                continue
            self.assertEqual(item.get(NS+"exported"), "false")
            tool_affinity = {"SearchQrActivity": "dev.omniflow.search.qr",
                             "SearchTextSelectionActivity": "dev.omniflow.search.text"}
            self.assertEqual(item.get(NS+"taskAffinity"), tool_affinity.get(name, "dev.omniflow.search.settings"))
            self.assertEqual(item.get(NS+"excludeFromRecents", "false"), "true" if name in tool_affinity else "false")
            self.assertNotIn(item.get(NS+"launchMode"), ("singleTask", "singleInstance"))
    def test_no_new_permissions_or_services(self):
        root = ET.parse(APP / "AndroidManifest.xml").getroot()
        self.assertEqual({p.get(NS+"name") for p in root.findall("uses-permission")},
            {"android.permission.READ_CONTACTS", "android.permission.READ_CALENDAR", "android.permission.CAMERA"})
        self.assertEqual(len(root.findall("application/service")), 4)
        self.assertFalse(root.findall("application/provider"))
    def test_search_closing_does_not_remove_settings_task(self):
        nav = text("SearchSettingsNavigation")
        self.assertIn("Intent.FLAG_ACTIVITY_NEW_TASK", nav)
        for flag in ["FLAG_ACTIVITY_CLEAR_TASK", "FLAG_ACTIVITY_CLEAR_TOP", "FLAG_ACTIVITY_MULTIPLE_TASK"]:
            self.assertNotIn(flag, nav)
        main = text("SearchMainActivity")
        self.assertIn("info.id == taskId", main)
        self.assertIn("info.baseIntent.component?.packageName == packageName", main)
    def test_settings_background_is_opaque_and_no_service(self):
        hub = text("SearchSettingsHubActivity")
        self.assertIn("scroll.setBackgroundColor(p.screen)", hub)
        self.assertNotIn("startService", hub)
        self.assertNotIn("startForegroundService", hub)
        self.assertIn("loader.close()", hub)
    def test_history_works_in_both_tasks_without_searching(self):
        personal = text("SearchPersonalActivity")
        self.assertIn("if (callingActivity != null)", personal)
        self.assertIn("Intent.ACTION_PROCESS_TEXT", personal)
        self.assertIn("Intent.EXTRA_PROCESS_TEXT, row.query", personal)
        self.assertNotIn("NativeRouteDispatch.execute", personal)
    def test_controls_have_separate_storage_not_second_route_database(self):
        store = text("SearchButtonIconStore")
        self.assertIn('search_button_icons_v1.json', store)
        self.assertIn("SearchAtomicFile.write", store)
        self.assertNotIn("NativeRouteStore.save", store)
        self.assertNotIn("defaultRuleId", store)
        self.assertIn("SourceIconSpec.parse", text("SearchButtonIconPolicy"))
    def test_icon_picker_uses_real_apps_and_paging(self):
        picker = text("SearchIconSettingsActivity")
        editor = text("SearchAppearanceEditorActivity")
        self.assertIn("SearchSettingsNavigation.editAppearance", picker)
        self.assertIn("NativeSearchIconResolver.listSources(applicationContext)", editor)
        self.assertIn('entry["packageName"]', editor)
        self.assertIn("found.take(40)", editor)
        self.assertIn("SearchProductPolicy.matches(filter.text.toString()", editor)
        self.assertIn("take(24)", picker)
        self.assertIn('sources["appsTruncated"] == true', editor)
        self.assertIn("应用图标目录已截断", editor)
        self.assertNotIn("QUERY_ALL_PACKAGES", picker + editor)
    def test_source_icon_writes_revalidate_same_rule(self):
        editor = text("SearchAppearanceEditorActivity")
        write = method(editor, "writeValue")
        self.assertIn("synchronized(NativeRouteStore)", write)
        self.assertIn("any { it == expectedRule }", write)
        self.assertIn("prefs.sourceIcons[id] == before", write)
        self.assertIn("prefs.copy(sourceIcons", write)
        self.assertIn('out.putString("expected_rule"', editor)
        self.assertIn('state.getString("expected_rule")', editor)
        self.assertNotRegex(editor, r"defaultRuleId\s*=(?!=)")
        self.assertNotIn("NativeRouteStore.save", editor)
    def test_icons_cannot_retarget_actions(self):
        policy = text("SearchButtonIconPolicy")
        self.assertIn("icons.keys.all { it in acceptedKeys }", policy)
        self.assertIn('targets.keys + setOf("button:assistant", "button:root")', policy)
        self.assertIn("current[key] == expected", policy)
        self.assertNotIn("startActivity", policy)
        self.assertNotIn("Intent", policy.split("internal object",1)[1])
    def test_icon_callbacks_cancelled_and_generation_checked(self):
        binder = text("SearchButtonIconBinder")
        self.assertIn("epoch == generation && bindings[view] === token && view.isAttachedToWindow", binder)
        self.assertIn("it.cancel(true)", binder)
        self.assertIn("panel.cancelIconLoads()", text("SearchMainActivity"))
        self.assertIn("iconBinder.cancel()", text("FloatingSearchPanel"))
    def test_builtin_source_icon_override_is_rendered(self):
        body = method(text("SearchMainActivity"), "loadSourceIcon")
        self.assertIn('spec?.kind == "glyph"', body)
        self.assertIn("val drawable = OmniGlyph(requireNotNull(spec.resource)", body)
        self.assertIn("else image.setImageDrawable(drawable)", body)
        self.assertIn("panel.setSelectedIconDrawable(drawable)", body)
    def test_optional_icons_do_not_gate_configuration(self):
        main = text("SearchMainActivity")
        self.assertNotIn("SearchButtonIconStore.read", method(main, "loadSettingsAndSources"))
        self.assertIn("SearchButtonIconStore.read", method(main, "loadPersonalExtras"))
        self.assertIn("icons.getOrDefault(emptyMap())", main)
    def test_api25_guards_are_at_each_calling_method(self):
        code = text("SearchPinnedShortcuts")
        for name in ["ownPins", "inspectOwnPins", "pin", "unpin", "validate", "launch"]:
            body = method(code, name)
            self.assertIn("if (Build.VERSION.SDK_INT < 25) throw", body, name)
        self.assertNotIn('SuppressLint("NewApi")', code)
        self.assertNotIn("@TargetApi", code)
    def test_modern_back_still_registered_and_legacy_is_local(self):
        personal = text("SearchPersonalActivity")
        self.assertIn("Build.VERSION.SDK_INT >= 33", personal)
        self.assertIn("OnBackInvokedCallback { requestBack() }", personal)
        self.assertIn("unregisterOnBackInvokedCallback", personal)
        self.assertEqual(personal.count('@android.annotation.SuppressLint("GestureBackNavigation")'),1)
        self.assertIn("override fun onBackPressed() { requestBack() }", personal)
        self.assertIn("放弃未保存修改", personal)
    def test_updated_query_limit_test_is_not_truncation(self):
        test = (ROOT / 'apps/search/app/src/test/java/dev/omniflow/omniflow/SearchCorePipelineTest.kt').read_text(encoding='utf-8')
        self.assertIn("assertTrue(rejected.terms.isEmpty())", test)
        self.assertIn("assertNotNull(rejected.error)", test)
        self.assertIn("assertEquals(payload, rejected.text)", test)
        self.assertIn("assertEquals(16, boundary.terms.size)", test)
    def test_settings_link_existing_unified_owners(self):
        hub = text("SearchSettingsHubActivity")
        for token in ["SearchSettingsNavigation.backup", 'personal(this, "pins")', 'personal(this, "apps")',
                      'personal(this, "history")', "SearchDisplayOptions.update", "OmniUiPreferences.update"]:
            self.assertIn(token,hub)
        self.assertNotIn("getSharedPreferences(", hub)
    def test_no_build_lint_waiver(self):
        gradle = (ROOT/'apps/search/app/build.gradle.kts').read_text(encoding='utf-8')
        for bad in ["abortOnError = false", 'disable +=', 'lintOptions', 'lintBaseline']:
            self.assertNotIn(bad,gradle)
        self.assertEqual([line.strip() for line in gradle.splitlines()
            if re.match(r"^\s*(?:implementation|api|runtimeOnly)\s*\(", line)],
            ['implementation("com.google.zxing:core:3.5.4")'])
        self.assertIn("minSdk = 24",gradle)
        self.assertIn("targetSdk = 36",gradle)
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), 25)

    def test_configured_entry_icons_share_source_override(self):
        main = text("SearchMainActivity")
        self.assertIn("panel.shortcutCardWithIcon(rule.name,", main)
        self.assertIn("panel.shortcutCardWithIcon(shortcut.name,", main)
        self.assertIn("item.configuredRule?.let { rule ->", main)
        self.assertIn("loadSourceIcon(rule, image, iconGeneration)", main)

    def test_default_custom_icon_survives_repaint(self):
        main = text("SearchMainActivity")
        self.assertIn("panel.setSelectedIconDrawable(drawable)", main)
        self.assertIn("resumedForInput && epoch == iconGeneration", main)
        self.assertIn("else sourceGlyph(rule)", main)

if __name__ == '__main__': unittest.main()
