"""Module boundary source inventory and selected-profile blocker guards."""
from pathlib import Path
import json
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import module_boundary_guard as guard


class ModuleBoundaryGuardTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / "modules").mkdir()
        self.catalog = {
            "schemaVersion": 1,
            "core": {"id": "core", "capabilities": ["router.open"]},
            "modules": [
                {"id": "browser", "capabilities": ["web.open"],
                 "required": ["core"], "optional": ["media"]},
                {"id": "media", "capabilities": ["media.play"],
                 "required": ["core"], "optional": []},
            ]
        }
        self.sources = {
            "native/android/MainActivity.kt": "core",
            "native/android/BrowserActivity.kt": "browser",
            "native/android/MediaPlayerActivity.kt": "media",
            "lib/main.dart": "core",
            "lib/src/pages/browser_page.dart": "browser",
            "lib/src/media/player.dart": "media",
        }
        self.contents = {
            "native/android/MainActivity.kt": "class MainActivity",
            "native/android/BrowserActivity.kt": "class BrowserActivity { val player: MediaPlayerActivity? = null }",
            "native/android/MediaPlayerActivity.kt": "class MediaPlayerActivity",
            "lib/main.dart": "import 'src/pages/browser_page.dart';",
            "lib/src/pages/browser_page.dart": "import '../media/player.dart';",
            "lib/src/media/player.dart": "class MediaPlayer {}",
        }
        self.write()

    def write(self):
        (self.root / "modules/catalog.json").write_text(
            json.dumps(self.catalog), encoding="utf-8")
        (self.root / "modules/source_owners.json").write_text(
            json.dumps({"schemaVersion": 1, "sources": self.sources}), encoding="utf-8")
        for path, content in self.contents.items():
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")

    def test_source_ownership_counts_and_profile_reports(self):
        catalog, owners = guard.load(self.root)
        result = guard.report(self.root, catalog, owners, {"core", "browser"})
        self.assertEqual(result["sourceCount"], 6)
        self.assertEqual(result["featureCount"], 2)
        self.assertIn({"from": "browser", "to": "media"},
                      [{k: e[k] for k in ("from", "to")}
                       for e in result["sourceProfileBlockers"]])
        self.assertIn({"from": "core", "to": "browser"},
                      [{k: e[k] for k in ("from", "to")}
                       for e in result["directReferenceCandidates"]])
        self.assertFalse(result["splitApkBuilt"])

    def test_reflection_string_is_not_a_compile_dependency(self):
        self.contents["native/android/MainActivity.kt"] = (
            'class MainActivity { val name = "BrowserActivity"; '
            '/* MediaPlayerActivity is optional */ }')
        self.write()
        catalog, owners = guard.load(self.root)
        result = guard.report(self.root, catalog, owners, {"core"})
        self.assertFalse(any(
            example.startswith("native/android/MainActivity.kt ->")
            for edge in result["sourceProfileBlockers"]
            for example in edge["examples"]
        ))

    def test_full_shell_and_second_dart_entry_are_owned_without_false_cap(self):
        self.sources["lib/main.dart"] = "full_shell"
        self.sources["lib/main_core.dart"] = "core"
        self.contents["lib/main_core.dart"] = "void main() {}"
        self.write()
        _, owners = guard.load(self.root)
        self.assertEqual(owners["lib/main.dart"], "full_shell")
        self.assertEqual(owners["lib/main_core.dart"], "core")

    def test_secondary_top_level_kotlin_class_cannot_escape_module_audit(self):
        self.sources["native/android/OptionalModels.kt"] = "browser"
        self.contents["native/android/OptionalModels.kt"] = (
            "package dev.omniflow.omniflow\n"
            "internal class BrowserUnlistedFailure(val code: String)"
        )
        self.contents["native/android/MainActivity.kt"] = (
            "class MainActivity { val failure: BrowserUnlistedFailure? = null }"
        )
        self.write()
        catalog, owners = guard.load(self.root)
        result = guard.report(self.root, catalog, owners, {"core"})
        self.assertTrue(any(
            edge["to"] == "browser" and
            any("OptionalModels.kt" in example for example in edge["examples"])
            for edge in result["sourceProfileBlockers"]
        ))

    def test_unowned_production_source_is_refused(self):
        path = self.root / "native/android/Unowned.kt"
        path.write_text("class Unowned", encoding="utf-8")
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_isolated_zip_entry_names_do_not_create_cross_module_edges(self):
        for module in ("browser", "media"):
            name = "native/android/" + module + "Entry.kt"
            self.sources[name] = module
            self.contents[name] = "package dev.omniflow.modules\nclass HostedModuleEntry\n"
        self.write()
        edges = guard.dependencies(self.root, self.sources)
        self.assertFalse(any("Entry.kt ->" in example for edge in edges for example in edge["examples"]))
        self.contents["native/android/MainActivity.kt"] = "class MainActivity(val invalid: HostedModuleEntry)"
        self.write()
        edges = guard.dependencies(self.root, self.sources)
        self.assertEqual({edge["to"] for edge in edges if edge["from"] == "core"}, {"browser", "media"})

    def test_other_duplicate_classes_are_still_rejected(self):
        self.contents["native/android/BrowserActivity.kt"] = "class CollidingClass"
        self.contents["native/android/MediaPlayerActivity.kt"] = "class CollidingClass"
        self.write()
        with self.assertRaisesRegex(guard.BoundaryError, "Ambiguous"):
            guard.dependencies(self.root, self.sources)

    def test_stale_source_is_refused(self):
        del self.contents["lib/src/media/player.dart"]
        self.write()
        (self.root / "lib/src/media/player.dart").unlink()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_symlink_is_refused(self):
        actual = self.root / "native/android/MediaPlayerActivity.kt"
        actual.unlink()
        try:
            actual.symlink_to(self.root / "lib/main.dart")
        except OSError as error:
            if getattr(error, "winerror", None) == 1314:
                self.skipTest("Windows account cannot create symbolic links")
            raise
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_invalid_ids_and_cycles_refused(self):
        self.catalog["modules"][0]["id"] = "core"
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)
        self.catalog["modules"][0]["id"] = "browser"
        self.catalog["modules"][0]["required"] = ["media"]
        self.catalog["modules"][1]["required"] = ["browser"]
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_invalid_capability_and_unresolved_dependency(self):
        self.catalog["modules"][0]["capabilities"] = ["media.play"]
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)
        self.catalog["modules"][0]["capabilities"] = ["web.open"]
        self.catalog["modules"][0]["optional"] = ["does_not_exist"]
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_traversal_and_unknown_owner_refused(self):
        self.sources["native/android/../illegal.kt"] = "core"
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)
        del self.sources["native/android/../illegal.kt"]
        self.sources["lib/src/media/player.dart"] = "unknown_module"
        self.write()
        with self.assertRaises(guard.BoundaryError):
            guard.load(self.root)

    def test_can_register_more_than_eight_modules(self):
        for i in range(12):
            self.catalog["modules"].append({
                "id": "feature" + str(i), "capabilities": ["extension." + str(i)],
                "required": ["core"], "optional": []})
        self.write()
        catalog, owners = guard.load(self.root)
        self.assertEqual(len(catalog["modules"]), 14)
        self.assertEqual(len(owners), 6)

    def test_unknown_profile_is_refused(self):
        catalog, owners = guard.load(self.root)
        with self.assertRaises(guard.BoundaryError):
            guard.report(self.root, catalog, owners, {"uninstalled_feature"})

    def test_relative_and_package_import_resolution(self):
        self.assertEqual(guard._dart_target(
            "lib/src/pages/browser_page.dart", "../media/player.dart"),
            "lib/src/media/player.dart")
        self.assertEqual(guard._dart_target(
            "lib/main.dart", "package:omniflow/src/media/player.dart"),
            "lib/src/media/player.dart")
        self.assertIsNone(guard._dart_target("lib/main.dart", "dart:async"))


if __name__ == "__main__":
    unittest.main()
