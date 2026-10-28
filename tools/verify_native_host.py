#!/usr/bin/env python3
"""Verify that the only desktop launcher is native and cannot eagerly create Flutter."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
main = root / "android/app/src/main"
ns = "{http://schemas.android.com/apk/res/android}"
manifest = ET.parse(main / "AndroidManifest.xml").getroot()
app = manifest.find("application")
assert app is not None
activities = app.findall("activity")
by_name = {a.get(ns + "name"): a for a in activities}
assert ".RouterEntryActivity" in by_name
assert ".MainActivity" in by_name
router = by_name[".RouterEntryActivity"]
flutter = by_name[".MainActivity"]
assert router.get(ns + "exported") == "true"
assert router.get(ns + "theme") == "@style/OmniFlowRouterTheme"
assert router.get(ns + "excludeFromRecents") == "true"
assert router.get(ns + "launchMode") == "singleTask"
link_filters = [
    f for f in router.findall("intent-filter")
    if any(a.get(ns + "name") == "android.intent.action.VIEW"
           for a in f.findall("action"))
]
assert len(link_filters) == 1, "Router must declare one browsable HTTP/HTTPS filter"
assert {d.get(ns + "scheme") for d in link_filters[0].findall("data")} == {"http", "https"}
assert "android.intent.category.BROWSABLE" in {
    c.get(ns + "name") for c in link_filters[0].findall("category")
}
services = {s.get(ns + "name"): s for s in app.findall("service")}
scheduler = services["androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService"]
assert scheduler.get(ns + "permission") == "android.permission.BIND_JOB_SERVICE"
assert router.get(ns + "taskAffinity") != flutter.get(ns + "taskAffinity")
# MainActivity is intentionally exported ONLY for Android PROCESS_TEXT.
# Its source validates the incoming action before consuming the selected text.
assert flutter.get(ns + "exported") == "true"
flutter_filters = flutter.findall("intent-filter")
assert len(flutter_filters) == 1, "Flutter host must have only PROCESS_TEXT as implicit entry"
process_filter = flutter_filters[0]
assert [x.get(ns + "name") for x in process_filter.findall("action")] == [
    "android.intent.action.PROCESS_TEXT"]
assert [x.get(ns + "name") for x in process_filter.findall("category")] == [
    "android.intent.category.DEFAULT"]
assert [x.get(ns + "mimeType") for x in process_filter.findall("data")] == ["text/plain"]
launchers = [
    a.get(ns + "name") for a in activities
    if any(x.get(ns + "name") == "android.intent.category.LAUNCHER"
           for f in a.findall("intent-filter")
           for x in f.findall("category"))
]
assert launchers == [".RouterEntryActivity"], launchers
src = (main / "kotlin/dev/omniflow/omniflow/RouterEntryActivity.kt").read_text(encoding="utf-8")
assert "class RouterEntryActivity : Activity()" in src
assert ": FlutterActivity()" not in src
assert "FlutterEngine(" not in src
assert "WebView(" not in src
assert "NativeRouteStore.load" in src
assert "NativeRouteStore.peekCached()" in src
assert "NativeRouteStore.loadCached(applicationContext)" in src
assert 'stage("first_predraw")' in src
assert 'reportFullyDrawn()' in src
assert "selectedId = uiPrefs.getString" not in src, (
    "Synchronous SharedPreferences read must not return to Activity.onCreate")
# P0.6: route configuration must not race the first translucent draw.
on_create_src = src.split("override fun onCreate(", 1)[1].split("override fun onNewIntent(", 1)[0]
assert "reloadRules()" not in on_create_src, "Rule thread must be deferred beyond first draw"
assert src.index("setContentView(root)") < src.index("root.viewTreeObserver.addOnPreDrawListener"), (
    "Use the attached observer, not the detached root observer")
assert 'stage("first_window_focus")' in src
assert 'stage("first_frame_posted")' in src
assert "root.post {" in src
assert "MainActivity::class.java" in src
assert "FLAG_ACTIVITY_NEW_TASK" in src
assert "startActivity(target)" in src
assert "不会自动切换应用" in src
rules = (main / "kotlin/dev/omniflow/omniflow/NativeRouteStore.kt").read_text(encoding="utf-8")
assert "FlutterSharedPreferences.preferences_pb" in rules
assert "readBytes()" in rules
assert "writeBytes(" not in rules and "delete(" not in rules
styles = ET.parse(main / "res/values/omniflow_glass_theme.xml").getroot()
router_styles = [s for s in styles.findall("style")
                 if s.get("name") == "OmniFlowRouterTheme"]
assert len(router_styles) == 1
items = {n.get("name"): (n.text or "").strip() for n in router_styles[0]}
assert items.get("android:windowIsTranslucent") == "true"
assert items.get("android:windowBackground") == "@android:color/transparent"
print("P0 native host: one launcher, separate tasks, lazy Flutter, read-only rules verified.")
# P0.7: there must be one Router SEARCH UI. Flutter is settings/browser only.
flutter_main = (root / "lib/main.dart").read_text(encoding="utf-8")
assert "full_workspace_pages.dart" in flutter_main
assert "FullWorkspacePages.destination(" in flutter_main
full_workspace = (root / "lib/src/workspace/full_workspace_pages.dart").read_text(encoding="utf-8")
assert "router_settings_page.dart" in full_workspace
assert "const RouterSettingsPage()" in full_workspace
assert "home_page.dart" not in flutter_main and "HomePage(" not in flutter_main
workspace_bridge = (root / "lib/src/workspace/workspace_bridge.dart").read_text(encoding="utf-8")
assert "static const wakeMethod = 'workspaceLaunchUpdated'" in workspace_bridge
assert 'call.method != wakeMethod' in workspace_bridge
assert 'await _transport.readPending()' in workspace_bridge
assert 'unawaited(retry())' in workspace_bridge
assert 'WorkspaceBridge(_workspaceChannel)' in flutter_main
assert "initialRoute: '/'" in flutter_main
assert not (root / "lib/src/pages/home_page.dart").exists(), (
    "Old Flutter Router UI must not be packaged after migration")
hub = (root / "lib/src/pages/router_settings_page.dart").read_text(encoding="utf-8")
for required in ("RuleManagerPage(", "RouteRepository", "SystemPermissionsPage(",
                 "打开搜索时自动唤起输入法", "权限与系统交互"):
    assert required in hub, required
manager_page = (root / "lib/src/pages/rule_manager_page.dart").read_text(encoding="utf-8")
for required in ("复制规则 JSON", "导入规则 JSON", "恢复样例规则"):
    assert required in manager_page, required
permissions_page = (root / "lib/src/pages/system_permissions_page.dart").read_text(encoding="utf-8")
for required in ("AccessibilitySettingsPage(", "授权搜索联系人", "授权搜索日历"):
    assert required in permissions_page, required
for retired in ("复制规则 JSON", "导入规则 JSON", "授权搜索联系人", "授权搜索日历",
                "不再提供第二套搜索入口", "打开邮件客户端", "撰写邮件"):
    assert retired not in hub, retired
main_activity = (main / "kotlin/dev/omniflow/omniflow/MainActivity.kt").read_text(encoding="utf-8")
assert "Intent.ACTION_PROCESS_TEXT" in main_activity
assert "Intent.EXTRA_PROCESS_TEXT" in main_activity
assert "captureActionContext(" in main_activity
assert "takeActionContext()" in main_activity
assert "source?.action != Intent.ACTION_PROCESS_TEXT" in main_activity
assert '"getWorkspaceLaunch"' in main_activity
assert '"ackWorkspaceLaunch"' in main_activity
assert '"workspaceLaunchUpdated"' in main_activity
assert "pendingSubmission" in src
assert "NativeLocalSearch.shouldSearchLocal(text)" in src
assert "NativeLocalSearch.search" in src
assert "NativeLocalSearch.open" in src
assert "addTextChangedListener" in src
native_local = main / "kotlin/dev/omniflow/omniflow/NativeLocalSearch.kt"
assert native_local.is_file()
local_source = native_local.read_text(encoding="utf-8")
assert "READ_CONTACTS" in local_source and "READ_CALENDAR" in local_source
assert "requestPermissions(" not in local_source
assert "FlutterEngine" not in local_source and "WebView(" not in local_source
print("P0.7: one Kotlin Router UI, Flutter settings host and native local search verified.")
# P0.7 UI decision: IME/search-source controls replace the redundant right-side
# Search button; SearchEvo ZIP import is deferred, not reachable from current UI.
assert 'top.addView(textButton("搜索")' not in src, (
    "Do not restore duplicate Search button to native Router input row")
assert 'uiPrefs.getBoolean("auto_show_keyboard", true)' in src
assert 'requestLaunchKeyboard()' in src
assert '"getRouterAutoKeyboard"' in main_activity
assert '"setRouterAutoKeyboard"' in main_activity
assert 'wantsLaunchKeyboard = uiPrefs.getBoolean' in src
assert "EditorInfo.IME_ACTION_SEARCH" in src
assert "setOnEditorActionListener" in src
assert 'if (chosen != null) execute(chosen, honorAlias = true)' in src
assert '默认搜索来源不可用' in src
assert 'SearchSelectionPolicy.initial' in src
assert 'FloatingSearchPanel' in src
assert 'NativeRouteDispatch.execute(this, route, ::openNativeBrowser)' in src
manager = (root / "lib/src/pages/rule_manager_page.dart").read_text(encoding="utf-8")
assert "SearchEvoImportPage(" not in manager
assert "_importSearchEvo" not in manager
assert "导入 SearchEvo ZIP" not in manager
assert "searchevo_import_page.dart" not in manager
assert not (root / "lib/src/pages/searchevo_import_page.dart").exists(), (
    "SearchEvo ZIP import belongs to a future optional migration tool, not current UI")
roadmap = (root / "docs/ROADMAP.md").read_text(encoding="utf-8")
assert "**低优先级/暂缓**：SearchEvo ZIP 备份导入" in roadmap
print("P0.7: IME-only search submission, deferred SearchEvo ZIP import verified.")


