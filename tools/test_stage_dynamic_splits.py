"""Native split staging contracts; these fixtures do not compile Android APKs.

Only the existing Core profile generator and Flutter executable discovery are
replaced. Real ownership checks, manifests and native source copies execute.
"""
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock
from xml.etree import ElementTree as ET

import stage_dynamic_splits as splits
from stage_core_profile import CoreStageRejected


A = "{http://schemas.android.com/apk/res/android}"
D = "{http://schemas.android.com/apk/distribution}"
ENGINE = "a" * 40


class DynamicSplitStagingTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.root = self.base / "repo"
        self.output = self.base / "output"
        self.classes = {
            "media": "MediaPlayerActivity",
            "browser": "BrowserActivity",
            "home": "OmniHomeActivity",
        }
        self.owners = {"lib/main_core.dart": "core",
                       "native/android/MainActivity.kt": "core"}
        self.put("lib/main_core.dart", "void main() {}\n")
        self.put("native/android/MainActivity.kt", "class MainActivity {}\n")
        for module, name in self.classes.items():
            native = "native/android/" + name + ".kt"
            dart = "lib/src/" + module + "/optional.dart"
            self.owners[native] = module
            self.owners[dart] = module
            self.put(native, "class " + name + " {}\n")
            self.put(dart, "class Optional" + module.title() + "Page {}\n")
            cleartext = ' android:usesCleartextTraffic="true"' if module != "home" else ""
            self.put("modules/android_manifests/" + module + ".xml",
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
                '<application' + cleartext + '><activity android:name="dev.omniflow.omniflow.' +
                name + '" android:exported="false" /></application></manifest>')
        self.put("modules/catalog.json", json.dumps({
            "schemaVersion": 1,
            "core": {"id": "core", "capabilities": ["router.open"]},
            "modules": [{"id": module, "capabilities": [module + ".open"],
                         "required": ["core"]} for module in self.classes],
        }))
        self.put("modules/source_owners.json", json.dumps({
            "schemaVersion": 1, "sources": self.owners,
        }))
        self.flutter = self.base / "sdk/bin/flutter.bat"
        self.flutter.parent.mkdir(parents=True)
        self.flutter.write_text("fixture only", encoding="utf-8")
        engine = self.flutter.parent / "cache/engine.stamp"
        engine.parent.mkdir()
        engine.write_text(ENGINE, encoding="utf-8")

    def put(self, relative, content):
        target = self.root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")

    def core_profile(self, root, output, module):
        self.assertEqual(root, self.root)
        self.assertEqual(module, "core")
        # Sentinel Core-only output: the dynamic generator must not add optional
        # Dart sources or put native feature implementations into the base.
        files = {
            "lib/main_core.dart": "void main() {}\n",
            "android/core/src/main/kotlin/dev/omniflow/omniflow/MainActivity.kt":
                "class MainActivity {}\n",
            "android/settings.gradle.kts":
                'pluginManagement {}\nplugins {\n'
                '    id("com.android.application") version "8.11.1" apply false\n'
                '}\ninclude(":app")\ninclude(":core")\n',
            "android/app/build.gradle.kts":
                'plugins { id("com.android.application") }\nandroid {\n'
                '    defaultConfig { versionCode = 9; versionName = "0.3.0" }\n'
                '}\ndependencies { implementation(project(":core")) }\n',
            "android/app/src/main/AndroidManifest.xml":
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
                '<application android:usesCleartextTraffic="false" /></manifest>',
            "android/app/src/main/assets/omniflow/module_profile.json":
                json.dumps({"schemaVersion": 1, "profile": "core", "installedModules": []}),
        }
        for relative, content in files.items():
            target = output / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")

    def generate(self, modules=None):
        modules = list(self.classes) if modules is None else modules
        with mock.patch.object(splits, "generate_profile", side_effect=self.core_profile) as core, \
                mock.patch.object(splits.shutil, "which", return_value=str(self.flutter)):
            result = splits.generate(self.root, self.output, modules)
        core.assert_called_once_with(self.root, self.output, "core")
        return result

    def test_one_core_base_has_no_optional_dart_or_native_implementations(self):
        result = self.generate()
        self.assertEqual(result["installedModules"], [])
        self.assertEqual(result["flutterTarget"], "lib/main_core.dart")
        self.assertFalse(result["deferredDartIncluded"])
        self.assertFalse(result["buildVerified"])
        self.assertFalse(result["deviceVerified"])
        self.assertEqual([p.relative_to(self.output).as_posix()
                          for p in (self.output / "lib").rglob("*.dart")],
                         ["lib/main_core.dart"])
        android = self.output / "android"
        self.assertEqual([p.name for p in (android / "core").rglob("*.kt")], ["MainActivity.kt"])
        self.assertFalse(list((android / "app").rglob("*.kt")))
        asset = json.loads((android / "app/src/main/assets/omniflow/module_profile.json")
                           .read_text(encoding="utf-8"))
        self.assertEqual(asset, {"schemaVersion": 1, "profile": "core", "installedModules": []})

    def test_all_native_splits_depend_on_the_same_base_and_keep_owned_sources(self):
        self.generate()
        android = self.output / "android"
        app = (android / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('dynamicFeatures += setOf(":media", ":browser", ":home")', app)
        settings = (android / "settings.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('id("com.android.dynamic-feature") version "8.11.1"', settings)
        self.assertIn('useModule("com.android.tools.build:gradle:${requested.version}")', settings)
        for module, name in self.classes.items():
            with self.subTest(module=module):
                self.assertEqual(settings.count('include(":' + module + '")'), 1)
                unit = android / module
                gradle = (unit / "build.gradle.kts").read_text(encoding="utf-8")
                self.assertIn('id("com.android.dynamic-feature")', gradle)
                self.assertIn('implementation(project(":app"))', gradle)
                self.assertIn('implementation(project(":core"))', gradle)
                self.assertNotIn("applicationId", gradle)
                self.assertNotIn("versionCode", gradle)
                self.assertNotIn('implementation(project(":' + module + '"))', app)
                native = list(unit.rglob("*.kt"))
                self.assertEqual([p.name for p in native], [name + ".kt"])
                self.assertEqual(native[0].read_bytes(),
                                 (self.root / "native/android" / (name + ".kt")).read_bytes())

    def test_feature_manifests_are_on_demand_and_preserve_native_entrypoints(self):
        self.generate()
        android = self.output / "android"
        for module, name in self.classes.items():
            with self.subTest(module=module):
                tree = ET.parse(android / module / "src/main/AndroidManifest.xml").getroot()
                distribution = tree.find(D + "module")
                self.assertIsNotNone(distribution.find(D + "delivery/" + D + "on-demand"))
                self.assertEqual(distribution.find(D + "fusing").get(D + "include"), "false")
                self.assertEqual(tree.find("application/activity").get(A + "name"),
                                 "dev.omniflow.omniflow." + name)
                self.assertNotIn(A + "usesCleartextTraffic", tree.find("application").attrib)
                # Bundletool requires dist:title to resolve in the base module.
                strings = ET.parse(android / "app/src/main/res/values" /
                                   (module + "_split_name.xml"))
                title = "omniflow_" + module + "_split_name"
                self.assertEqual(strings.getroot().find("string").get("name"), title)
                self.assertEqual(distribution.get(D + "title"), "@string/" + title)
                self.assertFalse(list((android / module / "src/main/res").rglob("*.xml")))
        base = ET.parse(android / "app/src/main/AndroidManifest.xml").getroot()
        self.assertEqual(base.find("application").get(A + "usesCleartextTraffic"), "true")

    def test_configuration_splits_are_disabled_for_single_file_module_picker(self):
        result = self.generate()
        self.assertFalse(result["configurationSplits"])
        app = (self.output / "android/app/build.gradle.kts").read_text(encoding="utf-8")
        for dimension in ("abi", "density", "language"):
            self.assertIn(dimension + " { enableSplit = false }", app)

    def test_media_and_browser_share_only_third_party_infrastructure_in_core(self):
        result = self.generate()
        self.assertEqual(result["sharedBaseLibraries"], ["okhttp", "guava"])
        app = (self.output / "android/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('implementation("com.squareup.okhttp3:okhttp:4.12.0")', app)
        self.assertIn('implementation("com.google.guava:guava:33.3.1-android")', app)
        self.assertNotIn("media3", app)
        self.assertFalse(list((self.output / "android/app").rglob("*.kt")))

    def test_media_alone_uses_shared_guava_without_shared_okhttp(self):
        result = self.generate(["media"])
        self.assertEqual(result["sharedBaseLibraries"], ["guava"])
        app = (self.output / "android/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('implementation("com.google.guava:guava:33.3.1-android")', app)
        self.assertNotIn("okhttp", app)

    def test_home_only_does_not_enable_cleartext_or_media_dependencies(self):
        result = self.generate(["home"])
        self.assertEqual(result["sharedBaseLibraries"], [])
        base = ET.parse(self.output / "android/app/src/main/AndroidManifest.xml").getroot()
        self.assertEqual(base.find("application").get(A + "usesCleartextTraffic"), "false")
        gradle = (self.output / "android/home/build.gradle.kts").read_text(encoding="utf-8")
        self.assertNotIn("media3", gradle)
        self.assertNotIn("okhttp", gradle)
        self.assertFalse((self.output / "android/browser").exists())

    def test_unsupported_dart_modules_fail_before_staging(self):
        for module in ("notes", "todo", "rss", "ai", "actions"):
            with self.subTest(module=module), mock.patch.object(splits, "generate_profile") as core:
                with self.assertRaisesRegex(CoreStageRejected, "Deferred Dart payload/loader"):
                    splits.generate(self.root, self.output, ["media", module])
                core.assert_not_called()
                self.assertFalse(self.output.exists())

    def test_empty_duplicate_and_cross_module_selections_fail_closed(self):
        for modules in ([], ["media", "media"]):
            with self.subTest(modules=modules):
                with self.assertRaisesRegex(CoreStageRejected, "unique native module"):
                    splits.plan(self.root, modules)
        self.put("native/android/BrowserActivity.kt",
                 "class BrowserActivity { val forbidden: MediaPlayerActivity? = null }\n")
        with mock.patch.object(splits, "generate_profile") as core:
            with self.assertRaisesRegex(CoreStageRejected, "Cross-module implementation dependency: browser"):
                splits.generate(self.root, self.output, ["browser"])
            core.assert_not_called()
            self.assertFalse(self.output.exists())


if __name__ == "__main__":
    unittest.main()
