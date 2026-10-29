"""Core-only generated AndroidManifest must include private installer and permission."""
import sys
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
from stage_core_profile import patch_manifest, CoreStageRejected

ANDROID = "{http://schemas.android.com/apk/res/android}"
HOST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application android:label="OmniFlow">
    <activity android:name=".MainActivity" android:exported="true"
      android:theme="@style/LaunchTheme" android:taskAffinity="">
      <meta-data android:name="io.flutter.embedding.android.NormalTheme"
        android:resource="@style/NormalTheme" />
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
    </activity>
  </application>
</manifest>
"""


class ModuleInstallerManifestTest(unittest.TestCase):
    def test_core_profile_includes_nonexported_native_installer(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "AndroidManifest.xml"
            path.write_text(HOST, encoding="utf-8")
            patch_manifest(path)
            root = ET.parse(path).getroot()
            app = root.find("application")
            activities = {node.get(ANDROID + "name"): node for node in app.findall("activity")}
            self.assertIn(".ModuleInstallActivity", activities)
            installer = activities[".ModuleInstallActivity"]
            self.assertEqual(installer.get(ANDROID + "exported"), "false")
            self.assertEqual(installer.get(ANDROID + "launchMode"), "singleTop")
            self.assertIsNone(installer.find("intent-filter"))
            self.assertIn("android.permission.REQUEST_INSTALL_PACKAGES",
                {x.get(ANDROID + "name") for x in root.findall("uses-permission")})
            self.assertEqual(activities[".MainActivity"].get(ANDROID + "exported"), "false")
            self.assertEqual(activities[".RouterEntryActivity"].get(ANDROID + "exported"), "true")

    def test_malformed_flutter_host_never_masquerades_as_installable(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "AndroidManifest.xml"
            path.write_text(HOST.replace('android.intent.category.LAUNCHER',
                                         'android.intent.category.DEFAULT'), encoding="utf-8")
            with self.assertRaises(CoreStageRejected):
                patch_manifest(path)
            self.assertNotIn("ModuleInstallActivity", path.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
