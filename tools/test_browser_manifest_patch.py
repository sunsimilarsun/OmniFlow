#!/usr/bin/env python3
"""Exercise generated-host browser manifest migration without SDK/Flutter."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/patch_android_manifest.py"
ANDROID = "{http://schemas.android.com/apk/res/android}"

FIXTURE = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="dev.omniflow.omniflow">
    <queries><intent>
      <action android:name="android.intent.action.MAIN" />
      <category android:name="android.intent.category.LAUNCHER" />
    </intent></queries>
    <application android:label="OmniFlow">
      <activity android:name=".MainActivity" android:exported="true"
        android:theme="@style/OmniFlowGlassLaunchTheme">
        <intent-filter>
          <action android:name="android.intent.action.MAIN" />
          <category android:name="android.intent.category.LAUNCHER" />
        </intent-filter>
      </activity>
    </application>
</manifest>
"""


class BrowserManifestTests(unittest.TestCase):
    def test_partial_zip_host_migration_removes_apk_route_and_rejects_export(self):
        for exported in ('false', 'true'):
            with self.subTest(exported=exported), tempfile.TemporaryDirectory() as tmp:
                manifest = Path(tmp) / 'AndroidManifest.xml'
                previous = FIXTURE.replace('<application ', '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/><application ')
                previous = previous.replace('</application>',
                    '<activity android:name=".ModuleInstallActivity" android:exported="false"/>'
                    f'<activity android:name=".BrowserHostActivity" android:exported="{exported}"/>'
                    '</application>')
                manifest.write_text(previous, encoding='utf-8')
                result = subprocess.run([sys.executable, str(SCRIPT), str(manifest)], capture_output=True, text=True)
                if exported == 'true':
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn('Unsafe ZIP host', result.stderr)
                else:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    text = manifest.read_text(encoding='utf-8')
                    self.assertNotIn('ModuleInstallActivity', text)
                    self.assertNotIn('REQUEST_INSTALL_PACKAGES', text)
                    self.assertEqual(1, text.count('android:name=".BrowserHostActivity"'))
                    self.assertEqual(1, text.count('android:name=".ZipProbeInstallActivity"'))

    def test_patch_is_idempotent_and_tasks_are_distinct(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(FIXTURE, encoding="utf-8")
            for _ in range(2):
                result = subprocess.run(
                    [sys.executable, str(SCRIPT), str(manifest)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
                parsed = ET.fromstring(manifest.read_text(encoding="utf-8"))
                app = parsed.find("application")
                self.assertEqual(app.get(ANDROID + "usesCleartextTraffic"), "true")
                permissions = {p.get(ANDROID + "name") for p in parsed.findall("uses-permission")}
                self.assertIn("android.permission.RECEIVE_BOOT_COMPLETED", permissions)
                activities = {a.get(ANDROID + "name"): a
                              for a in app.findall("activity")}
                self.assertEqual(len(activities), 9)
                installer = activities[".ZipProbeInstallActivity"]
                self.assertEqual(installer.get(ANDROID + "exported"), "false")
                self.assertFalse(installer.findall("intent-filter"))
                router = activities[".RouterEntryActivity"]
                view_filters = [
                    f for f in router.findall("intent-filter")
                    if any(a.get(ANDROID + "name") == "android.intent.action.VIEW"
                           for a in f.findall("action"))
                ]
                self.assertEqual(len(view_filters), 1)
                view_filter = view_filters[0]
                self.assertEqual({d.get(ANDROID + "scheme") for d in view_filter.findall("data")},
                                 {"http", "https"})
                self.assertIn("android.intent.category.BROWSABLE",
                    {c.get(ANDROID + "name") for c in view_filter.findall("category")})
                home = activities[".OmniHomeActivity"]
                self.assertEqual(home.get(ANDROID + "exported"), "true")
                self.assertEqual(home.get(ANDROID + "theme"), "@style/OmniFlowHomeTheme")
                home_filters = home.findall("intent-filter")
                self.assertEqual(len(home_filters), 1)
                self.assertEqual({c.get(ANDROID + "name") for c in
                    home_filters[0].findall("category")},
                    {"android.intent.category.HOME", "android.intent.category.DEFAULT"})
                self.assertEqual(home.get(ANDROID + "taskAffinity"),
                                 "dev.omniflow.omniflow.home")
                download_screen = activities[".MediaDownloadsActivity"]
                self.assertEqual(download_screen.get(ANDROID + "exported"), "false")
                self.assertFalse(download_screen.findall("intent-filter"))
                services = {srv.get(ANDROID + "name"): srv
                            for srv in app.findall("service")}
                scheduler = services[
                    "androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService"]
                self.assertEqual(scheduler.get(ANDROID + "permission"),
                    "android.permission.BIND_JOB_SERVICE")
                self.assertEqual(scheduler.get(ANDROID + "exported"), "true")
                media_service = services[".MediaDownloadService"]
                self.assertEqual(media_service.get(ANDROID + "exported"), "false")
                self.assertEqual(media_service.get(ANDROID + "foregroundServiceType"), "dataSync")
                player = activities[".MediaPlayerActivity"]
                self.assertEqual(player.get(ANDROID + "exported"), "false")
                self.assertEqual(player.get(ANDROID + "theme"), "@style/OmniFlowBrowserTheme")
                self.assertFalse(player.findall("intent-filter"))
                browser = activities[".BrowserActivity"]
                self.assertEqual(browser.get(ANDROID + "exported"), "false")
                self.assertEqual(browser.get(ANDROID + "documentLaunchMode"), "always")
                self.assertEqual(browser.get(ANDROID + "taskAffinity"),
                                 "dev.omniflow.omniflow.browser")
                self.assertFalse(browser.findall("intent-filter"))
                subscriptions = activities[".BrowserSubscriptionsActivity"]
                self.assertEqual(subscriptions.get(ANDROID + "exported"), "false")
                self.assertFalse(subscriptions.findall("intent-filter"))
                self.assertEqual(activities[".RouterEntryActivity"].get(
                    ANDROID + "excludeFromRecents"), "true")
                if _ == 0:
                    initial = manifest.read_text(encoding="utf-8")
                else:
                    self.assertEqual(manifest.read_text(encoding="utf-8"), initial)

    def test_partial_browser_declaration_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "AndroidManifest.xml"
            invalid = FIXTURE.replace("</application>", 
                '<activity android:name=".BrowserActivity" android:exported="true"/>'
                "</application>")
            manifest.write_text(invalid, encoding="utf-8")
            result = subprocess.run(
                [sys.executable, str(SCRIPT), str(manifest)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Unexpected BrowserActivity manifest", 
                          result.stderr + result.stdout)


    def test_existing_generated_host_migrates_missing_view_filter(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(FIXTURE, encoding="utf-8")
            first = subprocess.run([sys.executable, str(SCRIPT), str(manifest)],
                                   capture_output=True, text=True)
            self.assertEqual(first.returncode, 0, first.stderr or first.stdout)
            text = manifest.read_text(encoding="utf-8")
            # Simulate a generated host predating default-browser support.
            old_filter = ('            <intent-filter>\n'
                          '                <action android:name="android.intent.action.VIEW" />\n'
                          '                <category android:name="android.intent.category.DEFAULT" />\n'
                          '                <category android:name="android.intent.category.BROWSABLE" />\n'
                          '                <data android:scheme="http" />\n'
                          '                <data android:scheme="https" />\n'
                          '            </intent-filter>\n')
            self.assertIn(old_filter, text)
            manifest.write_text(text.replace(old_filter, "", 1), encoding="utf-8")
            upgraded = subprocess.run([sys.executable, str(SCRIPT), str(manifest)],
                                      capture_output=True, text=True)
            self.assertEqual(upgraded.returncode, 0,
                             upgraded.stderr or upgraded.stdout)
            updated = manifest.read_text(encoding="utf-8")
            self.assertEqual(updated.count('android.intent.action.VIEW'), 1)
            again = subprocess.run([sys.executable, str(SCRIPT), str(manifest)],
                                   capture_output=True, text=True)
            self.assertEqual(again.returncode, 0, again.stderr or again.stdout)
            self.assertEqual(manifest.read_text(encoding="utf-8"), updated)

    def test_incomplete_existing_view_filter_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(FIXTURE, encoding="utf-8")
            subprocess.run([sys.executable, str(SCRIPT), str(manifest)],
                           check=True, capture_output=True)
            text = manifest.read_text(encoding="utf-8")
            manifest.write_text(
                text.replace('<category android:name="android.intent.category.BROWSABLE" />',
                             '<category android:name="android.intent.category.DEFAULT" />', 1),
                encoding="utf-8")
            result = subprocess.run([sys.executable, str(SCRIPT), str(manifest)],
                                    capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Router VIEW filter", result.stderr + result.stdout)


if __name__ == "__main__":
    unittest.main()
