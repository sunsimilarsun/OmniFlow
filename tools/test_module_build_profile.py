"""Build-profile generator tests; no Android SDK required."""
from pathlib import Path
import json
import tempfile
import unittest

from module_build_profile import ProfileRejected, load_profile, write_asset


class ModuleProfileTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name)
        (self.repo / "modules" / "build_profiles").mkdir(parents=True)
        self.write("catalog.json", {
            "schemaVersion": 1,
            "core": {"id": "core", "capabilities": ["router.open"]},
            "modules": [{"id": "browser", "capabilities": ["web.open"]},
                        {"id": "todo", "capabilities": ["tasks.manage"]}]
        })
        self.write("build_profiles/full.json", {
            "schemaVersion": 1, "profile": "full",
            "installedModules": ["browser", "todo"]
        })
        self.write("build_profiles/core.json", {
            "schemaVersion": 1, "profile": "core", "installedModules": []
        })

    def write(self, relative, value):
        path = self.repo / "modules" / relative
        path.write_text(json.dumps(value), encoding="utf-8")

    def test_full_and_core_are_distinct(self):
        self.assertEqual(load_profile(self.repo, "full")["installedModules"],
                         ["browser", "todo"])
        self.assertEqual(load_profile(self.repo, "core")["installedModules"], [])

    def test_deterministic_asset_and_idempotent_rewrite(self):
        output = self.repo / "out" / "assets" / "omniflow" / "module_profile.json"
        profile = load_profile(self.repo, "full")
        write_asset(output, profile)
        raw = output.read_bytes()
        write_asset(output, profile)
        self.assertEqual(raw, output.read_bytes())
        self.assertEqual(json.loads(raw)["profile"], "full")

    def test_core_with_optional_feature_is_refused(self):
        self.write("build_profiles/core.json", {
            "schemaVersion": 1, "profile": "core",
            "installedModules": ["browser"]})
        with self.assertRaises(ProfileRejected):
            load_profile(self.repo, "core")

    def test_unknown_or_duplicate_feature_is_refused(self):
        for items in (["browser", "unknown"], ["browser", "browser"]):
            self.write("build_profiles/full.json", {
                "schemaVersion": 1, "profile": "full", "installedModules": items})
            with self.assertRaises(ProfileRejected):
                load_profile(self.repo, "full")

    def test_full_must_include_all_features(self):
        self.write("build_profiles/full.json", {
            "schemaVersion": 1, "profile": "full",
            "installedModules": ["browser"]})
        with self.assertRaises(ProfileRejected):
            load_profile(self.repo, "full")

    def test_invalid_profile_name_and_schema(self):
        with self.assertRaises(ProfileRejected):
            load_profile(self.repo, "../core")
        self.write("build_profiles/full.json", {
            "schemaVersion": 2, "profile": "full",
            "installedModules": ["browser", "todo"]})
        with self.assertRaises(ProfileRejected):
            load_profile(self.repo, "full")

    def test_symlinked_profile_is_refused(self):
        path = self.repo / "modules" / "build_profiles" / "core.json"
        path.unlink()
        try:
            path.symlink_to(self.repo / "modules" / "build_profiles" / "full.json")
        except OSError as error:
            if getattr(error, "winerror", None) == 1314:
                self.skipTest("Windows account cannot create symbolic links")
            raise
        with self.assertRaises(ProfileRejected):
            load_profile(self.repo, "core")

    def test_output_symlink_is_refused(self):
        source = self.repo / "target"
        source.write_text("retain", encoding="utf-8")
        output = self.repo / "linked"
        try:
            output.symlink_to(source)
        except OSError as error:
            if getattr(error, "winerror", None) == 1314:
                self.skipTest("Windows account cannot create symbolic links")
            raise
        with self.assertRaises(ProfileRejected):
            write_asset(output, load_profile(self.repo, "core"))
        self.assertEqual(source.read_text(encoding="utf-8"), "retain")

    def test_no_arbitrary_module_count_limit(self):
        names = ["feature" + str(i) for i in range(30)]
        self.write("catalog.json", {"schemaVersion": 1, "core": {"id": "core"},
            "modules": [{"id": name} for name in names]})
        self.write("build_profiles/full.json", {
            "schemaVersion": 1, "profile": "full",
            "installedModules": names})
        self.assertEqual(len(load_profile(self.repo, "full")["installedModules"]), 30)


if __name__ == "__main__":
    unittest.main()
