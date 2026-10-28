"""Fail-closed Android Gradle patch tests; no Flutter/SDK required."""
import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("room_patch", ROOT / "scripts/patch_content_room_host.py")
room = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(room)

SETTINGS = '''pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
}
'''
APP = '''plugins {
    id("com.android.application")
    id("kotlin-android")
    id("dev.flutter.flutter-gradle-plugin")
}
android {
    namespace = "dev.omniflow.omniflow"
    compileSdk = flutter.compileSdkVersion
    defaultConfig { minSdk = flutter.minSdkVersion }
}
'''


class RoomHostPatchTests(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.addCleanup(self.t.cleanup)
        self.host = Path(self.t.name) / "android"
        (self.host / "app").mkdir(parents=True)
        (self.host / "settings.gradle.kts").write_text(SETTINGS, encoding="utf-8")
        self.app = self.host / "app/build.gradle.kts"
        self.app.write_text(APP, encoding="utf-8")

    def test_read_only_then_apply_then_idempotent(self):
        initial = self.app.read_bytes()
        report = room.inspect(self.host)[3]
        self.assertTrue(report["changed"])
        self.assertEqual(initial, self.app.read_bytes())
        applied = room.apply(self.host)
        self.assertEqual(applied["kotlin"], "2.2.20")
        self.assertEqual(applied["room"], "2.6.1")
        text = self.app.read_text(encoding="utf-8")
        self.assertEqual(text.count("androidx.room:room-runtime:2.6.1"), 1)
        self.assertIn('id("kotlin-kapt")', text)
        self.assertIn('room.schemaLocation', text)
        self.assertIn('unitTests.isIncludeAndroidResources = true', text)
        self.assertNotRegex(text, r'id\("kotlin-kapt"\)\s+version')
        self.assertEqual(room.apply(self.host)["changed"], False)
        self.assertEqual(self.app.read_text(encoding="utf-8"), text)

    def test_both_host_versions_are_preserved(self):
        room.apply(self.host)
        self.assertEqual((self.host / "settings.gradle.kts").read_text(encoding="utf-8"), SETTINGS)
        self.assertIn('compileSdk = flutter.compileSdkVersion', self.app.read_text(encoding="utf-8"))

    def test_unowned_kapt_plugin_refuses_without_changes(self):
        self.app.write_text(APP.replace('id("kotlin-android")',
                            'id("kotlin-android")\n    id("kotlin-kapt") version "2.2.20"'),
                            encoding="utf-8")
        old = self.app.read_bytes()
        with self.assertRaises(room.Refused):
            room.apply(self.host)
        self.assertEqual(old, self.app.read_bytes())

    def test_existing_unrelated_processor_dependency_is_preserved(self):
        dependency = 'dependencies { kapt("custom:processor:1.0") }'
        self.app.write_text(APP + '\n' + dependency + '\n', encoding="utf-8")
        room.apply(self.host)
        text = self.app.read_text(encoding="utf-8")
        self.assertEqual(text.count(dependency), 1)
        self.assertEqual(text.count('id("kotlin-kapt")'), 1)
        self.assertNotRegex(text, r'id\("kotlin-kapt"\)\s+version')
        self.assertFalse(room.apply(self.host)["changed"])
        self.assertEqual(self.app.read_text(encoding="utf-8"), text)

    def test_modified_managed_block_refuses_without_overwrite(self):
        room.apply(self.host)
        text = self.app.read_text(encoding="utf-8").replace("room-runtime:2.6.1", "room-runtime:2.8.4")
        self.app.write_text(text, encoding="utf-8")
        with self.assertRaises(room.Refused):
            room.apply(self.host)
        self.assertIn("room-runtime:2.8.4", self.app.read_text(encoding="utf-8"))

    def test_multiple_gradle_dsl_refused(self):
        (self.host / "settings.gradle").write_text("something", encoding="utf-8")
        (self.host / "app/build.gradle").write_text("something", encoding="utf-8")
        with self.assertRaises(room.Refused):
            room.apply(self.host)

    def test_unknown_version_refused(self):
        (self.host / "settings.gradle.kts").write_text(SETTINGS.replace("2.2.20", "libs.versions.kotlin"),
                                                      encoding="utf-8")
        with self.assertRaises(room.Refused):
            room.apply(self.host)

    def test_windows_bom_crlf_preserved(self):
        raw = b'\xef\xbb\xbf' + APP.replace("\n", "\r\n").encode()
        self.app.write_bytes(raw)
        room.apply(self.host)
        changed = self.app.read_bytes()
        self.assertTrue(changed.startswith(b'\xef\xbb\xbf'))
        self.assertNotIn(b'\n', changed.replace(b'\r\n', b''))

    def test_cli_check_distinguishes_drift(self):
        cli = str(ROOT / "scripts/patch_content_room_host.py")
        p = subprocess.run([sys.executable, cli, str(self.host), "--check"], capture_output=True)
        self.assertEqual(p.returncode, 3, p.stderr)
        room.apply(self.host)
        p = subprocess.run([sys.executable, cli, str(self.host), "--check"], capture_output=True)
        self.assertEqual(p.returncode, 0, p.stderr)

    def test_bootstrap_both_platforms_include_room_patch_after_source_sync(self):
        sh = (ROOT / "scripts/bootstrap.sh").read_text(encoding="utf-8")
        ps = (ROOT / "scripts/bootstrap.ps1").read_text(encoding="utf-8-sig")
        self.assertEqual(sh.count('patch_content_room_host.py'), 1)
        self.assertEqual(ps.count('patch_content_room_host.py'), 1)
        self.assertLess(sh.index('sync_content_sources.py" --project "$root" --apply'),
                        sh.index('patch_content_room_host.py'))
        self.assertLess(ps.index('Sync-OmniContentSources -Apply'),
                        ps.index('patch_content_room_host.py'))


if __name__ == "__main__":
    unittest.main()
