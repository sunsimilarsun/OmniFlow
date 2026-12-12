"""Real ownership/dependency guards and isolated Android staging structure.

Only flutter-create is replaced by a deterministic SDK template. The production
source audit, profile reader, dependency pinning, copies and manifests execute.
These tests do not claim that the generated Android libraries were compiled.
"""
from pathlib import Path
import json
import subprocess
import tempfile
import unittest
from unittest import mock
from xml.etree import ElementTree as ET

from module_boundary_guard import BoundaryError
from stage_core_profile import CoreStageRejected
from stage_module_profile import generate, library_gradle, plan
from test_stage_core_profile import FLUTTER_MANIFEST


ANDROID = "{http://schemas.android.com/apk/res/android}"
ENGINE = "a" * 40
NOTES_MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application>
    <activity android:name="dev.omniflow.omniflow.content.DocumentsPickerActivity"
        android:exported="false" />
  </application>
</manifest>
"""


class IndependentModuleStagingTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.root = self.base / "repo"
        self.root.mkdir()
        self.owners = {
            "lib/main_core.dart": "core",
            "lib/main.dart": "full_shell",
            "lib/src/core/shared.dart": "core",
            "lib/src/notes/notes_page.dart": "notes",
            "lib/src/browser/browser_page.dart": "browser",
            "native/android/MainActivity.kt": "core",
            "native/android/RouterEntryActivity.kt": "core",
            "native/android/content/DocumentsWorkspace.kt": "notes",
            "native/android/BrowserActivity.kt": "browser",
        }
        files = {
            "lib/main_core.dart": "void main() {}\n",
            "lib/main.dart": "void main() {}\n",
            "lib/src/core/shared.dart":
                "import 'package:shared_preferences/shared_preferences.dart';\n",
            "lib/src/notes/notes_page.dart": "import 'package:xml/xml.dart';\nclass NotesPage {}\n",
            "lib/src/browser/browser_page.dart":
                "import 'package:flutter_markdown_plus/flutter_markdown_plus.dart';\n",
            "native/android/MainActivity.kt": "package dev.omniflow.omniflow\nclass MainActivity {}\n",
            "native/android/RouterEntryActivity.kt": "package dev.omniflow.omniflow\nclass RouterEntryActivity {}\n",
            "native/android/content/DocumentsWorkspace.kt": "class DocumentsWorkspace {}\n",
            "native/android/BrowserActivity.kt": "class BrowserActivity {}\n",
            "native/android/res/xml/omniflow_accessibility_service.xml": "<accessibility-service />",
            "native/android/res/values/omniflow_accessibility_strings.xml": "<resources />",
            "native/android/res/values/omniflow_glass_theme.xml": "<resources />",
            "pubspec.yaml": "name: omniflow\nversion: 0.3.0+9\n",
            "pubspec.lock": "packages:\n"
                "  shared_preferences:\n    dependency: direct main\n"
                "    source: hosted\n    version: \"2.5.5\"\n"
                "  xml:\n    dependency: direct main\n"
                "    source: hosted\n    version: \"6.6.1\"\n"
                "  flutter_markdown_plus:\n    dependency: direct main\n"
                "    source: hosted\n    version: \"1.0.12\"\n",
            "modules/flutter_entries/core.dart": "import 'main_core.dart' as core;\nvoid main() => core.main();\n",
            "modules/flutter_entries/notes.dart":
                "import 'package:omniflow/src/notes/notes_page.dart';\nvoid main() {}\n",
            "modules/android_manifests/notes.xml": NOTES_MANIFEST,
            "modules/proguard/omniflow_zip_host_v1.pro": "# fixture host ABI\n",
        }
        for relative, content in files.items():
            self.put(relative, content)
        self.put("modules/catalog.json", json.dumps({
            "schemaVersion": 1,
            "core": {"id": "core", "capabilities": ["router.open"]},
            "modules": [
                {"id": "notes", "capabilities": ["notes.edit"],
                 "required": ["core"], "optional": []},
                {"id": "browser", "capabilities": ["web.open"],
                 "required": ["core"], "optional": []},
            ],
        }))
        self.put("modules/source_owners.json", json.dumps({
            "schemaVersion": 1, "sources": self.owners,
        }))
        self.profile("core", [])
        self.profile("notes", ["notes"])
        self.sdk = self.base / "sdk"
        self.flutter = self.sdk / "bin/flutter.bat"
        self.flutter.parent.mkdir(parents=True)
        self.flutter.write_text("fixture only", encoding="utf-8")
        engine = self.sdk / "bin/cache/engine.stamp"
        engine.parent.mkdir()
        engine.write_text(ENGINE, encoding="utf-8")

    def put(self, relative, content):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def profile(self, module, members):
        self.put("modules/build_profiles/" + module + ".json", json.dumps({
            "schemaVersion": 1, "profile": module, "installedModules": members,
        }))

    def flutter_create(self, args, **kwargs):
        self.assertEqual(args[0], str(self.flutter))
        self.assertEqual(args[1:-1], ["create", "--no-pub", "--platforms=android",
                                     "--org", "dev.omniflow", "--project-name", "omniflow"])
        root = Path(args[-1])
        for relative, content in {
            "lib/main.dart": "void main() {}\n",
            "test/widget_test.dart": "generated starter test\n",
            "analysis_options.yaml": "include: package:flutter_lints/flutter.yaml\n",
            "android/app/src/main/AndroidManifest.xml": FLUTTER_MANIFEST,
            "android/settings.gradle.kts":
                'plugins {\n    id("com.android.application") version "8.11.1" apply false\n'
                '    id("org.jetbrains.kotlin.android") version "2.1.0" apply false\n}\n'
                'include(":app")\n',
            "android/build.gradle.kts":
                "allprojects { repositories { google(); mavenCentral() } }\n",
            "android/local.properties":
                "sdk.dir=" + (self.base / "android-sdk").as_posix() + "\n"
                "flutter.sdk=" + self.sdk.as_posix() + "\n",
            "android/gradle.properties":
                "org.gradle.jvmargs=-Xmx8G\nandroid.useAndroidX=true\n",
            "android/app/build.gradle.kts":
                'plugins { id("com.android.application") }\n'
                'android { defaultConfig { minSdk = flutter.minSdkVersion } }\n',
        }.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        return subprocess.CompletedProcess(args, 0, stdout="", stderr="")

    def generate(self, module):
        output = self.base / (module + "-output")
        with mock.patch("stage_module_profile.shutil.which", return_value=str(self.flutter)), \
                mock.patch("stage_core_profile.subprocess.run", side_effect=self.flutter_create):
            result = generate(self.root, output, module)
        return output, result

    def test_preflight_selects_exact_core_and_single_feature_sources(self):
        data = plan(self.root, "notes")
        self.assertEqual(data["nativeCompilationUnits"], ["core", "feature"])
        self.assertEqual(data["installedModules"], ["notes"])
        self.assertEqual(set(data["sourcePaths"]), {
            source for source, owner in self.owners.items() if owner in {"core", "notes"}
        })
        self.assertFalse(data["dynamicSplit"])
        self.assertEqual(plan(self.root, "core")["nativeCompilationUnits"], ["core"])

    def test_preflight_rejects_unknown_module_and_extra_profile_members(self):
        with self.assertRaisesRegex(CoreStageRejected, "Unknown independent module"):
            plan(self.root, "unregistered")
        for members in [[], ["notes", "browser"], ["browser"]]:
            with self.subTest(members=members):
                self.profile("notes", members)
                with self.assertRaisesRegex(CoreStageRejected, "exactly its selected module"):
                    plan(self.root, "notes")

    def test_native_cross_feature_reference_is_rejected_before_creating_output(self):
        self.put("native/android/content/DocumentsWorkspace.kt",
                 "class DocumentsWorkspace { val hidden: BrowserActivity? = null }\n")
        output = self.base / "rejected"
        with self.assertRaisesRegex(CoreStageRejected, "Cross-module implementation references"):
            generate(self.root, output, "notes")
        self.assertFalse(output.exists())

    def test_dart_cross_feature_import_is_rejected_by_the_real_guard(self):
        self.put("lib/src/notes/notes_page.dart",
                 "import '../browser/browser_page.dart';\n")
        with self.assertRaisesRegex(CoreStageRejected, "Cross-module implementation references"):
            plan(self.root, "notes")

    def test_unowned_source_cannot_be_silently_omitted(self):
        self.put("native/android/UnexpectedFeature.kt", "class UnexpectedFeature {}\n")
        with self.assertRaisesRegex(BoundaryError, "Unowned or retired production source"):
            plan(self.root, "notes")

    def test_missing_entry_or_manifest_is_rejected_before_creating_output(self):
        for relative in ["modules/flutter_entries/notes.dart",
                         "modules/android_manifests/notes.xml"]:
            with self.subTest(template=relative):
                template = self.root / relative
                saved = template.read_text(encoding="utf-8")
                template.unlink()
                try:
                    output = self.base / "missing-template"
                    with self.assertRaisesRegex(CoreStageRejected, "entry/manifest"):
                        generate(self.root, output, "notes")
                    self.assertFalse(output.exists())
                finally:
                    template.write_text(saved, encoding="utf-8")

    def test_core_sources_are_staged_in_a_library_and_app_contains_no_kotlin(self):
        output, result = self.generate("core")
        android = output / "android"
        self.assertEqual(result["nativeCompilationUnits"], ["core"])
        self.assertTrue((android / "core/src/main/kotlin/dev/omniflow/omniflow/MainActivity.kt").is_file())
        self.assertFalse((android / "app/src/main/kotlin").exists())
        self.assertFalse((android / "feature").exists())
        settings = (android / "settings.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('include(":core")', settings)
        self.assertNotIn('include(":feature")', settings)
        app = (android / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('implementation(project(":core"))', app)
        self.assertNotIn('implementation(project(":feature"))', app)
        self.assertNotIn('implementation(project(":core"))',
                         (android / "core/build.gradle.kts").read_text(encoding="utf-8"))

    def test_library_copies_only_manifest_theme_not_flutter_only_styles(self):
        self.put("modules/android_manifests/notes.xml", NOTES_MANIFEST.replace(
            '<application>', '<application android:theme="@style/OmniFlowBrowserTheme">'))
        self.put("native/android/res/values/omniflow_glass_theme.xml",
                 '<resources><style name="OmniFlowBrowserTheme" parent="android:style/Theme.Material.Light.NoActionBar"/>'
                 '<style name="OmniFlowGlassTheme" parent="NormalTheme"/></resources>')
        output, _ = self.generate("notes")
        copied = (output / "android/feature/src/main/res/values/omniflow_host_theme.xml").read_text(encoding="utf-8")
        self.assertIn("OmniFlowBrowserTheme", copied)
        self.assertNotIn("NormalTheme", copied)

    def test_feature_sources_and_core_sources_are_separate_compilation_units(self):
        output, _ = self.generate("notes")
        android = output / "android"
        kotlin = Path("src/main/kotlin/dev/omniflow/omniflow")
        core = android / "core" / kotlin
        feature = android / "feature" / kotlin
        self.assertTrue((core / "MainActivity.kt").is_file())
        self.assertFalse((core / "content/DocumentsWorkspace.kt").exists())
        self.assertTrue((feature / "content/DocumentsWorkspace.kt").is_file())
        self.assertFalse((feature / "MainActivity.kt").exists())
        self.assertFalse((android / "app/src/main/kotlin").exists())
        self.assertFalse(list(android.rglob("BrowserActivity.kt")))
        feature_gradle = (android / "feature/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('implementation(project(":core"))', feature_gradle)
        self.assertNotIn("media3", feature_gradle)
        self.assertIn(ENGINE, feature_gradle)

    def test_selected_dart_entry_and_dependencies_exclude_other_modules(self):
        output, _ = self.generate("notes")
        spec = (output / "pubspec.yaml").read_text(encoding="utf-8")
        self.assertIn("shared_preferences: 2.5.5", spec)
        self.assertIn("xml: 6.6.1", spec)
        self.assertNotIn("flutter_markdown_plus", spec)
        self.assertNotIn("^", spec)
        self.assertTrue((output / "lib/src/notes/notes_page.dart").is_file())
        self.assertFalse((output / "lib/src/browser/browser_page.dart").exists())
        self.assertFalse((output / "lib/main.dart").exists())
        self.assertEqual((output / "lib/main_module.dart").read_text(encoding="utf-8"),
                         (self.root / "modules/flutter_entries/notes.dart").read_text(encoding="utf-8"))

    def test_android_version_properties_preserve_sdk_paths_and_source_version(self):
        output, _ = self.generate("notes")
        properties = (output / "android/local.properties").read_text(encoding="utf-8")
        self.assertIn("sdk.dir=" + (self.base / "android-sdk").as_posix(), properties)
        self.assertIn("flutter.sdk=" + self.sdk.as_posix(), properties)
        self.assertIn("flutter.buildMode=debug\n", properties)
        self.assertIn("flutter.versionName=0.3.0\n", properties)
        self.assertIn("flutter.versionCode=9\n", properties)

    def test_feature_manifest_and_membership_match_only_selected_module(self):
        output, _ = self.generate("notes")
        android = output / "android"
        feature = ET.parse(android / "feature/src/main/AndroidManifest.xml").getroot()
        activity = feature.find("application/activity")
        self.assertEqual(activity.get(ANDROID + "name"),
                         "dev.omniflow.omniflow.content.DocumentsPickerActivity")
        self.assertEqual(activity.get(ANDROID + "exported"), "false")
        core = ET.parse(android / "core/src/main/AndroidManifest.xml").getroot()
        self.assertEqual(list(core), [])
        asset = json.loads((android / "app/src/main/assets/omniflow/module_profile.json").read_text(encoding="utf-8"))
        self.assertEqual(asset["installedModules"], ["notes"])
        app = ET.parse(android / "app/src/main/AndroidManifest.xml").getroot()
        self.assertIsNotNone(app.find("queries/intent"))
        self.assertNotIn("android.permission.QUERY_ALL_PACKAGES", {
            entry.get(ANDROID + "name") for entry in app.findall("uses-permission")
        })

    def test_media_dependencies_are_not_added_to_other_libraries(self):
        media = library_gradle("media", ENGINE)
        for artifact in ["exoplayer", "exoplayer-hls", "exoplayer-dash", "ui",
                         "database", "datasource", "session"]:
            self.assertIn("androidx.media3:media3-" + artifact + ":1.9.4", media)
        self.assertIn("com.squareup.okhttp3:okhttp:4.12.0", media)
        self.assertNotIn("media3", library_gradle("core", ENGINE))
        self.assertNotIn("okhttp", library_gradle("notes", ENGINE))

    def test_media_callback_classes_are_stable_without_changing_other_modules(self):
        for flag in ("-Xsam-conversions=class", "-Xlambdas=class"):
            self.assertIn(flag, library_gradle("media", ENGINE))
            for module in ("core", "browser", "home", "notes", "todo", "rss", "ai", "actions"):
                self.assertNotIn(flag, library_gradle(module, ENGINE))


if __name__ == "__main__":
    unittest.main()
