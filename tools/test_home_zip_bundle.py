#!/usr/bin/env python3
"""Source-only Home ZIP package/manifest guards. Not an Android device test."""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from package_home_zip import HomeBundleRejected, PREFIX, REQUIRED, FORBIDDEN, validate_classes
from verify_home_zip_release_pair import ReleasePairRejected, inspect_home_zip


class HomeZipBundleTests(unittest.TestCase):
    def test_all_required_home_classes_and_no_core_copy(self):
        validate_classes(set(REQUIRED))
        with self.assertRaises(HomeBundleRejected):
            validate_classes(REQUIRED - {PREFIX + "OmniHomeActivity;"})
        with self.assertRaises(HomeBundleRejected):
            validate_classes(REQUIRED | {next(iter(FORBIDDEN))})
        with self.assertRaises(HomeBundleRejected):
            validate_classes(REQUIRED | {"Landroidx/media3/exoplayer/ExoPlayer;"})

    def fixture(self, root: Path, *, manifest_overrides: dict | None = None) -> Path:
        values = {
            "schemaVersion": 1,
            "id": "home",
            "versionCode": 1,
            "minCoreVersionCode": 13,
            "interfaceVersion": 1,
            "entryClass": "dev.omniflow.omniflow.HomeZipEntry",
        }
        values.update(manifest_overrides or {})
        target = root / "home.zip"
        with zipfile.ZipFile(target, "w") as jar:
            jar.writestr("module.json", json.dumps(values))
            jar.writestr("classes.dex", b"dex\\n035\\x00".decode("unicode_escape").encode("latin1") + b"x" * 128)
            jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\\n")
            jar.writestr("META-INF/MOD.SF", "Signature-Version: 1.0\\n")
            jar.writestr("META-INF/MOD.RSA", b"dummy-signer-not-verified")
        return target

    def test_required_home_manifest_fields(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.fixture(Path(tmp))
            result = inspect_home_zip(path)
            self.assertEqual(result["moduleId"], "home")
            self.assertEqual(result["minCoreVersionCode"], 13)

    def test_reject_core12_or_unexpected_entry(self):
        for fields in (
            {"minCoreVersionCode": 12},
            {"entryClass": "dev.omniflow.omniflow.OtherEntry"},
            {"id": "browser"},
            {"interfaceVersion": 2},
            {"versionCode": 0},
        ):
            with self.subTest(fields=fields), tempfile.TemporaryDirectory() as tmp:
                with self.assertRaises(ReleasePairRejected):
                    inspect_home_zip(self.fixture(Path(tmp), manifest_overrides=fields))

    def test_unsigned_archive_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.fixture(Path(tmp))
            with zipfile.ZipFile(path, "w") as jar:
                jar.writestr("module.json", "{}")
                jar.writestr("classes.dex", b"dex\\n035\\x00")
            with self.assertRaises(ReleasePairRejected):
                inspect_home_zip(path)


if __name__ == "__main__":
    unittest.main()
