"""Adversarial artifact fixtures; SDK signatures are mocked, never device evidence."""
from __future__ import annotations

import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from browser_split_release import PACKAGE
from test_verify_module_artifact import dex
from verify_dynamic_splits import PROFILE, verify


class DynamicSplitVerifierTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        base = Path(temporary.name)
        self.root, self.project, self.artifacts = [base / name for name in ("repo", "stage", "apk")]
        self.artifacts.mkdir()
        self.owners = {"lib/main_core.dart": "core", "lib/src/notes.dart": "notes"}
        self.names = {}
        self.identities = {}
        self.definitions = {}
        for owner in ("core", "media", "browser", "home", "notes"):
            relative = "native/android/" + owner.title() + "Api.kt"
            self.owners[relative] = owner
            self.write(self.root / relative,
                       "package dev.omniflow.omniflow\nclass " + owner.title() + "Api\n")
            self.definitions[owner] = ["Ldev/omniflow/omniflow/" + owner.title() + "Api;"]
            if owner != "notes":
                target = self.project / "android" / owner / "src/main/kotlin/dev/omniflow/omniflow" / Path(relative).name
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(self.root / relative, target)
                self.names[owner] = "0.3.0"
                self.identities[owner] = {"packageName": PACKAGE, "versionCode": 9,
                                          "splitName": "" if owner == "core" else owner,
                                          "signerSha256": ["a" * 64]}
        self.write(self.root / "lib/main_core.dart", "// 中文 Core\nvoid main() {}\n")
        self.write(self.root / "lib/src/notes.dart", "void notes() {}\n")
        self.write(self.project / "lib/main_core.dart", (self.root / "lib/main_core.dart").read_text(encoding="utf-8"))
        entry = "import 'package:omniflow/main_core.dart' as core;\nvoid main() => core.main();\n"
        self.write(self.root / "modules/flutter_entries/core.dart", entry)
        self.write(self.project / "lib/main_module.dart", entry)
        self.json(self.root / "modules/source_owners.json", {"schemaVersion": 1, "sources": self.owners})
        self.json(self.root / "modules/catalog.json", {
            "schemaVersion": 1, "core": {"id": "core", "capabilities": []},
            "modules": [{"id": owner, "capabilities": [owner + ".open"]}
                        for owner in ("media", "browser", "home", "notes")],
        })
        self.stage = {"schemaVersion": 1, "baseProfile": "core", "installedModules": [],
                      "flutterTarget": "lib/main_core.dart", "nativeSplits": ["media", "browser", "home"],
                      "configurationSplits": False, "deferredDartIncluded": False}
        self.json(self.project / "DYNAMIC_SPLIT_STAGE.json", self.stage)
        self.json(self.project / "android/app/src/main/assets/omniflow/module_profile.json", PROFILE)
        for owner in ("core", "media", "browser", "home"):
            self.apk(owner)
        identity = patch("verify_dynamic_splits.apk_identity", side_effect=self.identity)
        badging = patch("verify_dynamic_splits.run_tool", side_effect=self.badging)
        identity.start()
        badging.start()
        self.addCleanup(identity.stop)
        self.addCleanup(badging.stop)

    @staticmethod
    def write(path, value):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(value, encoding="utf-8")

    def json(self, path, value):
        self.write(path, json.dumps(value, ensure_ascii=False))

    def apk(self, owner, extra=(), omit=False):
        with zipfile.ZipFile(self.artifacts / ("OmniFlow-" + owner.title() + ".apk"), "w") as archive:
            archive.writestr("AndroidManifest.xml", "manifest fixture")
            archive.writestr("classes.dex", dex(([] if omit else self.definitions[owner]) + list(extra)))
            if owner == "core":
                archive.writestr("assets/omniflow/module_profile.json", json.dumps(PROFILE))

    @staticmethod
    def owner(path):
        return Path(path).stem.removeprefix("OmniFlow-").lower()

    def identity(self, path, *_):
        return dict(self.identities[self.owner(path)])

    def badging(self, command):
        return "package: name='" + PACKAGE + "' versionCode='9' versionName='" + self.names[self.owner(command[-1])] + "'"

    def verify(self):
        return verify(self.root, self.project, self.artifacts, aapt="mock-aapt", apksigner="mock-apksigner")

    def test_matching_real_zip_and_dex_fixtures(self):
        result = self.verify()
        self.assertTrue(result["verified"], result["errors"])
        self.assertFalse(result["deviceTested"])
        self.assertEqual(len(result["apks"]), 4)
        self.assertEqual(result["sources"]["sourceCount"], 5)

    def test_source_drift_and_optional_dart_are_rejected(self):
        self.write(self.project / "lib/main_core.dart", "void changed() {}")
        self.write(self.project / "lib/src/notes.dart", "void notes() {}")
        result = self.verify()
        self.assertFalse(result["verified"])
        self.assertTrue(result["sources"]["optionalDartIncluded"])
        self.assertTrue(any("changed staged source" in error for error in result["errors"]))

    def test_split_identity_version_name_and_signer_mismatch(self):
        self.identities["media"]["splitName"] = ""
        self.identities["browser"]["signerSha256"] = ["b" * 64]
        self.names["home"] = "0.4.0"
        result = self.verify()
        self.assertFalse(result["verified"])
        self.assertTrue(any("split identity mismatch" in error for error in result["errors"]))
        self.assertTrue(any("signerSha256" in error for error in result["errors"]))
        self.assertTrue(any("versionName" in error for error in result["errors"]))

    def test_foreign_owner_missing_class_and_cross_apk_duplicate(self):
        self.apk("media", extra=self.definitions["notes"], omit=True)
        self.apk("browser", extra=["Lthirdparty/Duplicate;"])
        self.apk("home", extra=["Lthirdparty/Duplicate;"])
        result = self.verify()
        self.assertFalse(result["verified"])
        self.assertTrue(result["apks"][1]["foreignOwnerClasses"])
        self.assertTrue(result["apks"][1]["missingDeclaredClasses"])
        self.assertEqual(result["duplicateClassesAcrossApks"][0]["class"], "Lthirdparty/Duplicate;")

    def test_media3_never_allowed_in_base(self):
        self.apk("core", extra=["Landroidx/media3/Player;"])
        self.assertFalse(self.verify()["verified"])

    def test_okhttp_only_allowed_when_shared_dependency_declared(self):
        self.apk("core", extra=["Lokhttp3/OkHttpClient;"])
        self.assertFalse(self.verify()["verified"])
        self.stage["sharedBaseLibraries"] = ["okhttp", "guava"]
        self.json(self.project / "DYNAMIC_SPLIT_STAGE.json", self.stage)
        result = self.verify()
        self.assertTrue(result["verified"], result["errors"])


if __name__ == "__main__":
    unittest.main()
