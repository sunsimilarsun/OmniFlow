"""Isolated Core source staging and mandatory dependency closure tests."""
from pathlib import Path
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from xml.etree import ElementTree as ET

from stage_core_profile import (CoreStageRejected, core_dependencies, patch_manifest,
                                plan, stage, configure_core_gradle, zip_abi_plan)

FLUTTER_MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application android:name="${applicationName}" android:label="OmniFlow">
    <activity android:name=".MainActivity" android:exported="true"
        android:theme="@style/LaunchTheme" android:taskAffinity="">
      <meta-data android:name="io.flutter.embedding.android.NormalTheme"
          android:resource="@style/NormalTheme"/>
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
            "native/android/MainActivity.kt": "package dev.omniflow.omniflow\nclass MainActivity {}\n",
            "native/android/RouterEntryActivity.kt": "package dev.omniflow.omniflow\nclass RouterEntryActivity {}\n",
            "native/android/BrowserActivity.kt": "package dev.omniflow.omniflow\nclass BrowserActivity {}\n",
            "native/android/res/xml/omniflow_accessibility_service.xml": "<x/>",
            "native/android/res/values/omniflow_accessibility_strings.xml": "<x/>",
            "native/android/res/values/omniflow_glass_theme.xml": "<x/>",
            "pubspec.yaml": "name: omniflow\nversion: 0.3.3+12\n",
            "modules/proguard/omniflow_zip_host_v1.pro": "# fixture\n",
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

    def test_core_dependencies_use_selected_imports_and_exact_lock_versions(self):
        self.put("lib/main_core.dart", "import 'package:flutter/material.dart';\n"
                 "import 'package:omniflow/src/core.dart';\n"
                 "import 'package:shared_preferences/shared_preferences.dart';\n"
                 "void main() {}\n")
        self.put("lib/main.dart", "import 'package:xml/xml.dart';\n")
        self.put("pubspec.lock", 'packages:\n'
                 '  shared_preferences:\n'
                 '    dependency: "direct main"\n'
                 '    source: hosted\n'
                 '    version: "2.5.5"\n'
                 '  xml:\n'
                 '    dependency: "direct main"\n'
                 '    source: hosted\n'
                 '    version: "6.6.1"\n')
        self.assertEqual(core_dependencies(self.root, ["lib/main_core.dart"]),
                         {"shared_preferences": "2.5.5"})

    def test_core_dependency_missing_from_lock_refuses_unpinned_build(self):
        self.put("lib/main_core.dart", "import 'package:missing_package/api.dart';\n")
        self.put("pubspec.lock", 'packages:\n')
        with self.assertRaisesRegex(CoreStageRejected, 'missing_package'):
            core_dependencies(self.root, ["lib/main_core.dart"])

    def test_core_manifest_preserves_glass_workspace_and_scoped_app_visibility(self):
        manifest = self.root.parent / "AndroidManifest.xml"
        manifest.write_text(FLUTTER_MANIFEST, encoding="utf-8")
        patch_manifest(manifest)
        tree = ET.fromstring(manifest.read_text(encoding="utf-8"))
        attr = "{http://schemas.android.com/apk/res/android}"
        activities = {activity.get(attr + "name"): activity
                      for activity in tree.findall("application/activity")}
        main_activity = activities[".MainActivity"]
        self.assertEqual(main_activity.get(attr + "exported"), "false")
        self.assertEqual(main_activity.get(attr + "theme"), "@style/OmniFlowGlassLaunchTheme")
        self.assertEqual(main_activity.get(attr + "taskAffinity"),
                         "dev.omniflow.omniflow.workspace")
        self.assertEqual(main_activity.find("meta-data").get(attr + "resource"),
                         "@style/OmniFlowGlassTheme")
        self.assertEqual(main_activity.findall("intent-filter"), [])
        query = tree.find("queries/intent")
        self.assertEqual(query.find("action").get(attr + "name"), "android.intent.action.MAIN")
        self.assertEqual(query.find("category").get(attr + "name"),
                         "android.intent.category.LAUNCHER")
        permissions = {permission.get(attr + "name") for permission in tree.findall("uses-permission")}
        self.assertEqual(permissions, {
            "android.permission.READ_CONTACTS", "android.permission.READ_CALENDAR",
            "android.permission.INTERNET",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.POST_NOTIFICATIONS", "android.permission.WAKE_LOCK",
            "android.permission.ACCESS_NETWORK_STATE", "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.SCHEDULE_EXACT_ALARM",
            "com.android.alarm.permission.SET_ALARM",
        })
        alarm = tree.find("application/receiver[@" + attr + "name='.TodoAlarmReceiver']")
        self.assertEqual(alarm.get(attr + "enabled"), "false")
        self.assertEqual(alarm.get(attr + "exported"), "false")
        launchers = [name for name, activity in activities.items()
                     if any(category.get(attr + "name") == "android.intent.category.LAUNCHER"
                            for category in activity.findall("intent-filter/category"))]
        self.assertEqual(launchers, [".RouterEntryActivity"])

    def test_stage_generated_host_excludes_browser_sources(self):
        fake_flutter = self.root.parent / "fake_flutter.py"
        fake_flutter.write_text(
            "#!/usr/bin/env python3\n"
            "import sys\nfrom pathlib import Path\n"
            "root=Path(sys.argv[-1])\n"
            "(root/'lib').mkdir(parents=True,exist_ok=True)\n"
            "(root/'lib/main.dart').write_text('void main() {}', encoding='utf-8')\n"
            "(root/'test').mkdir()\n"
            "(root/'test/widget_test.dart').write_text('starter', encoding='utf-8')\n"
            "(root/'analysis_options.yaml').write_text('include: package:flutter_lints/flutter.yaml', encoding='utf-8')\n"
            "(root/'android/app/src/main').mkdir(parents=True,exist_ok=True)\n"
            "(root/'android/app/build.gradle.kts').write_text('android { defaultConfig { minSdk = flutter.minSdkVersion } }', encoding='utf-8')\n"
            "(root/'android/app/src/main/AndroidManifest.xml').write_text(" +
            repr(FLUTTER_MANIFEST) + ", encoding='utf-8')\n",
            encoding="utf-8",
        )
        fake_flutter.chmod(0o755)
        target = self.root.parent / "core-output"
        real_run = subprocess.run

        def run_fake_flutter(args, **kwargs):
            self.assertEqual(args[1:-1], ["create", "--no-pub", "--platforms=android",
                                         "--org", "dev.omniflow", "--project-name", "omniflow"])
            return real_run([sys.executable, str(fake_flutter), *args[1:]], **kwargs)

        # Execute the fixture through Python on every OS instead of relying on
        # POSIX shebang support. The actual staging/copy/manifest code still runs.
        with mock.patch("stage_core_profile.subprocess.run", side_effect=run_fake_flutter):
            result = stage(self.root, target, flutter=sys.executable)
        self.assertEqual(result["installedModules"], [])
        kotlin = target / "android/app/src/main/kotlin/dev/omniflow/omniflow"
        self.assertTrue((kotlin / "MainActivity.kt").is_file())
        self.assertFalse((kotlin / "BrowserActivity.kt").exists())
        self.assertTrue((target / "lib/main_core.dart").exists())
        local_properties = (target / "android/local.properties").read_text(encoding="utf-8")
        self.assertIn("flutter.versionCode=12", local_properties)
        self.assertIn("flutter.versionName=0.3.3", local_properties)
        staged_status = json.loads((target / "CORE_STAGE_STATUS.json").read_text(encoding="utf-8"))
        self.assertEqual(staged_status["androidVersionCode"], 12)
        self.assertEqual(staged_status["androidVersionName"], "0.3.3")
        self.assertEqual(staged_status["releaseSigningPurpose"], "local-test")
        self.assertTrue(staged_status["releaseMinifyEnabled"])
        self.assertTrue(staged_status["releaseShrinkResources"])
        self.assertFalse((target / "lib/main.dart").exists())
        self.assertFalse((target / "test").exists())
        self.assertNotIn("flutter_lints", (target / "analysis_options.yaml").read_text(encoding="utf-8"))
        self.assertEqual(json.loads((target /
            "android/app/src/main/assets/omniflow/module_profile.json"
            ).read_text(encoding="utf-8"))["profile"], "core")
        xml = (target / "android/app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
        self.assertIn(".RouterEntryActivity", xml)
        self.assertIn(".OmniFlowAccessibilityService", xml)
        self.assertFalse(json.loads((target / "CORE_STAGE_STATUS.json"
                                     ).read_text(encoding="utf-8"))["apkGenerated"])

    def test_output_cannot_be_overwritten(self):
        output = self.root.parent / "exists"
        output.mkdir()
        with self.assertRaises(CoreStageRejected):
            stage(self.root, output, flutter="not_needed")

    def test_actual_feature_references_keep_core_api_without_private_implementation(self):
        self.put("native/android/BrowserActivity.kt", "package dev.omniflow.omniflow\nclass BrowserActivity(val host: MainActivity)\n")
        inventory = zip_abi_plan(self.root, self.owners)
        self.assertEqual([item["class"] for item in inventory], ["dev.omniflow.omniflow.MainActivity"])
        self.assertEqual(inventory[0]["referencedBy"], ["native/android/BrowserActivity.kt"])

    def test_release_configuration_has_explicit_optimization_and_signing_purpose(self):
        gradle = self.root / "build.gradle.kts"
        for purpose, expected in (("local-test", 'getByName("debug")'),
                                  ("production", 'getByName("omniflowProduction")')):
            gradle.write_text("minSdk = flutter.minSdkVersion\n", encoding="utf-8")
            configure_core_gradle(gradle, release_signing=purpose)
            result = gradle.read_text(encoding="utf-8")
            for token in ("minSdk = 24", 'buildTypes.configureEach',
                          'abiFilters.clear()', 'abiFilters.add("arm64-v8a")',
                          "isMinifyEnabled = true", "isShrinkResources = true",
                          "omniflow_zip_references.pro", expected):
                self.assertIn(token, result)
            self.assertNotIn("-storepass", result)
        with self.assertRaises(CoreStageRejected):
            configure_core_gradle(gradle, release_signing="unknown")


if __name__ == "__main__":
    unittest.main()
