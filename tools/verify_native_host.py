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
assert router.get(ns + "taskAffinity") != flutter.get(ns + "taskAffinity")
assert flutter.get(ns + "exported") == "false"
launchers = [
    a.get(ns + "name") for a in activities
    if any(x.get(ns + "name") == "android.intent.category.LAUNCHER"
           for f in a.findall("intent-filter")
           for x in f.findall("category"))
]
assert launchers == [".RouterEntryActivity"], launchers
src = (main / "kotlin/dev/omniflow/omniflow/RouterEntryActivity.kt").read_text()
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
rules = (main / "kotlin/dev/omniflow/omniflow/NativeRouteStore.kt").read_text()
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
