#!/usr/bin/env python3
"""B1 integration guard; Android/Kotlin compile is still required for acceptance."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
main = root / "android/app/src/main"
kotlin = main / "kotlin/dev/omniflow/omniflow"
manifest = ET.parse(main / "AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
application = manifest.find("application")
assert application is not None
assert application.get(ns + "usesCleartextTraffic") == "true", (
    "Android 9+ must permit explicitly browsed legacy HTTP sites")
activities = {a.get(ns + "name"): a for a in application.findall("activity")}
for required in (".RouterEntryActivity", ".BrowserActivity", ".MainActivity"):
    assert required in activities, required

browser_activity = activities[".BrowserActivity"]
router_activity = activities[".RouterEntryActivity"]
assert browser_activity.get(ns + "exported") == "false"
assert browser_activity.get(ns + "launchMode") == "standard"
assert browser_activity.get(ns + "documentLaunchMode") == "always"
assert browser_activity.get(ns + "excludeFromRecents") == "false"
assert browser_activity.get(ns + "theme") == "@style/OmniFlowBrowserTheme"
assert browser_activity.get(ns + "taskAffinity") not in (
    router_activity.get(ns + "taskAffinity"),
    activities[".MainActivity"].get(ns + "taskAffinity")
)
assert router_activity.get(ns + "excludeFromRecents") == "true"
assert len(browser_activity.findall("intent-filter")) == 0
assert sum(
    1 for activity in activities.values()
    for intent_filter in activity.findall("intent-filter")
    if any(c.get(ns + "name") == "android.intent.category.LAUNCHER"
           for c in intent_filter.findall("category"))
) == 1

router = (kotlin / "RouterEntryActivity.kt").read_text(encoding="utf-8")
browser = (kotlin / "BrowserActivity.kt").read_text(encoding="utf-8")
policy = (kotlin / "BrowserUrlPolicy.kt").read_text(encoding="utf-8")
history = (kotlin / "BrowserHistoryStore.kt").read_text(encoding="utf-8")
dispatch = (kotlin / "NativeRouteDispatch.kt").read_text(encoding="utf-8")
assert 'NativeRouteDispatch.execute(this, route, ::openNativeBrowser)' in router
assert 'rule.mode=="internalBrowser"' in dispatch
assert 'openInternal(route.url)' in dispatch
assert 'setPackage(rule.packageName)' in dispatch
assert 'setClassName(rule.packageName!!,rule.targetClass)' in dispatch
assert 'packageManager.resolveActivity' in dispatch
assert 'FLAG_ACTIVITY_NEW_TASK' in dispatch
# R4+ Core must start the optional Browser via a stable component contract.
entry = (kotlin / "FeatureEntryPoints.kt").read_text(encoding="utf-8")
assert "FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)" in router
assert "startActivity(FeatureEntryPoints.browser(this, url = normalized))" in router
assert "FLAG_ACTIVITY_NEW_DOCUMENT" in entry
assert "FLAG_ACTIVITY_MULTIPLE_TASK" in entry
assert 'const val BROWSER_URL = "omniflow.browserUrl"' in entry
assert "BrowserActivity::class.java" not in router
assert 'openFlutterHost(route.url)' not in router
assert "WebView(" not in router and "FlutterEngine(" not in router
assert "class BrowserActivity : Activity()" in browser
assert "WebView(this)" in browser
assert "WebViewClient()" in browser and "WebChromeClient()" in browser
assert "javascriptEnabled = true" in browser or "javaScriptEnabled = true" in browser
for prohibited_network_setting in ("allowFileAccess = false",
                                    "allowContentAccess = false",
                                    "mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW"):
    assert prohibited_network_setting in browser
assert "onSaveInstanceState" in browser
assert "onBackPressed" in browser
assert "showTabs()" in browser and "MAX_TABS = 8" in browser
assert "BrowserHistoryStore" in browser
assert "DownloadManager.Request" in browser
assert 'setPositiveButton("下载")' in browser
assert "warnIfCleartext" in browser
assert "onShowCustomView" in browser
assert 'scheme != "http" && scheme != "https"' in policy
assert "allowFileAccess = true" not in browser
assert "SharedPreferences" in history or "getSharedPreferences" in history

styles = ET.parse(main / "res/values/omniflow_glass_theme.xml").getroot()
browser_styles = [style for style in styles.findall("style")
                  if style.get("name") == "OmniFlowBrowserTheme"]
assert len(browser_styles) == 1
browser_style_items = {
    i.get("name"): (i.text or "").strip() for i in browser_styles[0]
}
assert browser_style_items.get("android:windowBackground") == "@android:color/white"
assert browser_style_items.get("android:windowIsTranslucent") is None

flutter_app = (root / "lib/main.dart").read_text(encoding="utf-8")
pubspec = (root / "pubspec.yaml").read_text(encoding="utf-8")
assert "BrowserPage" not in flutter_app
assert "browser_page.dart" not in flutter_app
assert not (root / "lib/src/pages/browser_page.dart").exists()
assert "flutter_inappwebview" not in pubspec
bridge = (kotlin / "MainActivity.kt").read_text(encoding="utf-8")
settings = (root / "lib/src/pages/router_settings_page.dart").read_text(encoding="utf-8")
assert '"openNativeBrowser" -> if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER))' in bridge
assert 'result.error("MODULE_DISABLED"' in bridge
assert "FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)" in bridge
assert "startActivity(FeatureEntryPoints.browser(this))" in bridge
assert "BrowserActivity::class.java" not in bridge
assert "打开内置浏览器" in settings
assert "AndroidRouter().openNativeBrowser()" in settings

print("B1: native document BrowserActivity, lazy WebView, tabs/history/download, settings-only Flutter verified.")
