#!/usr/bin/env python3
"""H0 native HOME regression checks: run without Flutter/Android SDK."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PATCH = ROOT / "scripts/patch_android_manifest.py"
A = "{http://schemas.android.com/apk/res/android}"
FIXTURE = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<queries><intent><action android:name="android.intent.action.MAIN"/>
<category android:name="android.intent.category.LAUNCHER"/></intent></queries>
<application><activity android:name=".MainActivity" android:exported="true">
<intent-filter><action android:name="android.intent.action.MAIN"/>
<category android:name="android.intent.category.LAUNCHER"/></intent-filter>
</activity></application></manifest>"""


def patch(path):
    return subprocess.run([sys.executable, str(PATCH), str(path)],
                          capture_output=True, text=True)


class HomeIntegrationTests(unittest.TestCase):
    def test_generated_manifest_keeps_router_and_home_separate(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "AndroidManifest.xml"
            file.write_text(FIXTURE, encoding="utf-8")
            first = patch(file)
            self.assertEqual(first.returncode, 0, first.stderr)
            before = file.read_bytes()
            again = patch(file)
            self.assertEqual(again.returncode, 0, again.stderr)
            self.assertEqual(before, file.read_bytes())
            root = ET.fromstring(before)
            activities = {el.get(A + "name"): el for el in
                          root.find("application").findall("activity")}
            self.assertEqual(activities[".MainActivity"].get(A + "exported"), "false")
            home = activities[".OmniHomeActivity"]
            router = activities[".RouterEntryActivity"]
            self.assertEqual(home.get(A + "exported"), "true")
            self.assertEqual(home.get(A + "theme"), "@style/OmniFlowHomeTheme")
            self.assertNotEqual(home.get(A + "taskAffinity"),
                                router.get(A + "taskAffinity"))
            self.assertEqual(len(home.findall("intent-filter")), 1)
            home_actions = [a.get(A + "name") for a in
                            home.findall(".//intent-filter/action")]
            home_cats = {c.get(A + "name") for c in
                         home.findall(".//intent-filter/category")}
            self.assertEqual(home_actions, ["android.intent.action.MAIN"])
            self.assertEqual(home_cats, {"android.intent.category.HOME",
                                         "android.intent.category.DEFAULT"})
            self.assertNotIn("android.intent.category.LAUNCHER", home_cats)
            router_cats = {c.get(A + "name") for c in
                           router.findall(".//intent-filter/category")}
            self.assertIn("android.intent.category.LAUNCHER", router_cats)

    def test_reject_incomplete_legacy_home_declaration(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "AndroidManifest.xml"
            file.write_text(FIXTURE.replace("</application>",
                '<activity android:name=".OmniHomeActivity" android:exported="true">'
                '<intent-filter><action android:name="android.intent.action.MAIN"/>'
                '<category android:name="android.intent.category.LAUNCHER"/>'
                '</intent-filter></activity></application>'), encoding="utf-8")
            result = patch(file)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Unsafe OmniHomeActivity", result.stderr + result.stdout)

    def test_bootstraps_and_runtime_isolation(self):
        linux = (ROOT / "scripts/bootstrap.sh").read_text(encoding="utf-8")
        windows = (ROOT / "scripts/bootstrap.ps1").read_text(encoding="utf-8-sig")
        self.assertTrue((ROOT / "scripts/bootstrap.ps1").read_bytes().startswith(
            b"\xef\xbb\xbf"), "PowerShell 5.1 requires UTF-8 BOM")
        home = (ROOT / "native/android/OmniHomeActivity.kt").read_text(encoding="utf-8")
        model = (ROOT / "native/android/HomeLayoutStore.kt").read_text(encoding="utf-8")
        for src in [linux, windows]:
            self.assertIn("OmniHomeActivity.kt", src)
            self.assertIn("HomeLayoutStore.kt", src)
        for forbidden in ("FlutterEngine", "WebView(", "ExoPlayer", "MediaOfflineDownloads"):
            self.assertNotIn(forbidden, home)
        self.assertIn("Executors.newSingleThreadExecutor", home)
        self.assertIn("launcher.startMainActivity", home)
        self.assertIn("createRequestRoleIntent(RoleManager.ROLE_HOME)", home)
        self.assertIn("AppWidgetHost(this, 41201)", home)
        coordinator = (ROOT / "native/android/HomeWidgetCoordinator.kt").read_text(encoding="utf-8")
        self.assertIn("startAppWidgetConfigureActivityForResult", coordinator)
        self.assertIn("HomeWidgetCoordinator", home)
        policy = (ROOT / "native/android/HomeLayoutModel.kt").read_text(encoding="utf-8")
        self.assertIn("removed.pins.isEmpty() && removed.widgets.isEmpty()", policy)
        self.assertIn("HomeLayoutPolicy.commit", model)

    def test_flutter_settings_explicit_preview(self):
        kotlin = (ROOT / "native/android/MainActivity.kt").read_text(encoding="utf-8")
        bridge = (ROOT / "lib/src/services/android_router.dart").read_text(encoding="utf-8")
        page = (ROOT / "lib/src/pages/router_settings_page.dart").read_text(encoding="utf-8")
        self.assertIn('"openHomePreview"', kotlin)
        preview = kotlin.split('"openHomePreview" ->', 1)[1].split('"openRssReader" ->', 1)[0]
        self.assertIn("FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.HOME)", preview)
        self.assertIn("startActivity(FeatureEntryPoints.homePreview(this))", preview)
        self.assertLess(preview.index("FeatureEntryPoints.isAvailable"),
                        preview.index("startActivity("))
        entrypoints = (ROOT / "native/android/FeatureEntryPoints.kt").read_text(encoding="utf-8")
        self.assertIn('HOME_ACTIVITY = "dev.omniflow.omniflow.OmniHomeActivity"', entrypoints)
        self.assertIn('HOME_PREVIEW = "dev.omniflow.home.PREVIEW"', entrypoints)
        self.assertIn("setClassName(context.packageName, HOME_ACTIVITY)", entrypoints)
        self.assertIn("putExtra(HOME_PREVIEW, true)", entrypoints)
        self.assertIn("openHomePreview()", bridge)
        self.assertIn("预览 OmniFlow Home", page)
        self.assertIn("RSS 订阅与信息卡片", page)
        self.assertNotIn("OmniFlow 邮箱", page)
        self.assertIn("else if (isPreview)", (ROOT / "native/android/OmniHomeActivity.kt").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
