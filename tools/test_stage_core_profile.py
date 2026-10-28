"""Isolated Core source staging and mandatory dependency closure tests."""
from pathlib import Path
import json
import os
import tempfile
import unittest

from stage_core_profile import CoreStageRejected, patch_manifest, plan, stage

FLUTTER_MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application android:label="OmniFlow">
    <activity android:name=".MainActivity" android:exported="true">
      <intent-filter>
        <action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/>
      </intent-filter>
    </activity>
  </application>
</manifest>
"""


class CoreStagingTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "repo"
        self.root.mkdir()
        self.owners = {
            "lib/main_core.dart": "core",
            "lib/main.dart": "full_shell",
            "native/android/MainActivity.kt": "core",
            "native/android/RouterEntryActivity.kt": "core",
            "native/android/BrowserActivity.kt": "browser",
        }
        for p, value in {
            "lib/main_core.dart": "void main() {}\n",
            "lib/main.dart": "void main() {}\n",
            "native/android/MainActivity.kt": "class MainActivity {}\n",
            "native/android/RouterEntryActivity.kt": "class RouterEntryActivity {}\n",
            "native/android/BrowserActivity.kt": "class BrowserActivity {}\n",
            "native/android/res/xml/omniflow_accessibility_service.xml": "<x/>",
            "native/android/res/values/omniflow_accessibility_strings.xml": "<x/>",
            "native/android/res/values/omniflow_glass_theme.xml": "<x/>",
            "pubspec.yaml": "name: omniflow\nversion: 0.3.0+9\n",
        }.items():
            self.put(p, value)
        self.put("modules/catalog.json", json.dumps({
            "schemaVersion": 1, "core": {
                "id": "core", "capabilities": ["router.open"]},
            "modules": [{"id": "browser", "capabilities": ["web.open"],
                         "required": ["core"], "optional": []}]
        }))
        self.put("modules/source_owners.json",
                 json.dumps({"schemaVersion": 1, "sources": self.owners}))
        self.put("modules/build_profiles/core.json",
                 json.dumps({"schemaVersion": 1, "profile": "core",
                             "installedModules": []}))

    def put(self, p, content):
        target = self.root / p
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")

    def test_preflight_identifies_excluded_module_code(self):
        report = plan(self.root)
        self.assertEqual(report["coreSourceCount"], 3)
        self.assertEqual(report["excludedModuleSources"], 2)
        self.assertEqual(report["installedModules"], [])
        self.assertEqual(report["referenceBlockers"], [])
        self.assertFalse(report["apkGenerated"])

    def test_core_reference_to_browser_blocks_build(self):
        self.put("native/android/RouterEntryActivity.kt",
                 "class RouterEntryActivity { val browser: BrowserActivity? = null }")
        data = plan(self.root)
        self.assertTrue(data["referenceBlockers"])
        with self.assertRaises(CoreStageRejected):
            stage(self.root, self.root.parent / "reject", flutter="missing_flutter")
        self.assertFalse((self.root.parent / "reject").exists())

    def test_stage_generated_host_excludes_browser_sources(self):
        fake_flutter = self.root.parent / "fake_flutter.py"
        fake_flutter.write_text(
            "#!/usr/bin/env python3\n"
            "import sys\nfrom pathlib import Path\n"
            "root=Path(sys.argv[-1])\n"
            "(root/'lib').mkdir(parents=True,exist_ok=True)\n"
            "(root/'lib/main.dart').write_text('void main() {}')\n"
            "(root/'android/app/src/main').mkdir(parents=True,exist_ok=True)\n"
            "(root/'android/app/src/main/AndroidManifest.xml').write_text(" +
            repr(FLUTTER_MANIFEST) + ")\n",
            encoding="utf-8",
        )
        fake_flutter.chmod(0o755)
        target = self.root.parent / "core-output"
        result = stage(self.root, target, flutter=str(fake_flutter))
        self.assertEqual(result["installedModules"], [])
        kotlin = target / "android/app/src/main/kotlin/dev/omniflow/omniflow"
        self.assertTrue((kotlin / "MainActivity.kt").is_file())
        self.assertFalse((kotlin / "BrowserActivity.kt").exists())
        self.assertTrue((target / "lib/main_core.dart").exists())
        self.assertFalse((target / "lib/main.dart").exists())
        self.assertEqual(json.loads((target /
            "android/app/src/main/assets/omniflow/module_profile.json"
            ).read_text())["profile"], "core")
        xml = (target / "android/app/src/main/AndroidManifest.xml").read_text()
        self.assertIn(".RouterEntryActivity", xml)
        self.assertIn(".OmniFlowAccessibilityService", xml)
        self.assertFalse(json.loads((target / "CORE_STAGE_STATUS.json"
                                     ).read_text())["apkGenerated"])

    def test_output_cannot_be_overwritten(self):
        output = self.root.parent / "exists"
        output.mkdir()
        with self.assertRaises(CoreStageRejected):
            stage(self.root, output, flutter="not_needed")


if __name__ == "__main__":
    unittest.main()
