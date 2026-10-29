"""Static Media ZIP + Core 13 verification rejects wrong manifests and DEX.

Synthetic signatures and DEX are only parsing fixtures; no cryptographic,
Android PackageManager or actual D8 verification is claimed by these tests.
"""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from verify_media_zip_release_pair import (
    REQUIRED_DEX, FORBIDDEN, ENTRY, inspect_media_zip,
)
from verify_zip_release_pair import ReleasePairRejected


class MediaZipReleasePairTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.file = Path(self.temp.name) / "media.zip"
        self.manifest = {
            "schemaVersion": 1,
            "id": "media",
            "versionCode": 1,
            "minCoreVersionCode": 13,
            "interfaceVersion": 1,
            "entryClass": ENTRY,
        }
        self.dex_defs = REQUIRED_DEX.copy()

    def write(self, overrides=None, omit=(), extras=None):
        manifest = {**self.manifest, **(overrides or {})}
        files = {
            "module.json": json.dumps(manifest),
            "classes.dex": b"dex\n035\x00" + bytes(128),
            "META-INF/MANIFEST.MF": "Manifest-Version: 1.0\n",
            "META-INF/MEDIA.SF": "synthetic test fixture",
            "META-INF/MEDIA.RSA": b"signature fixture",
        }
        for name in omit:
            files.pop(name, None)
        files.update(extras or {})
        with zipfile.ZipFile(self.file, "w") as archive:
            for name, value in files.items():
                archive.writestr(name, value)

    def inspect(self):
        with patch("verify_media_zip_release_pair.dex_class_definitions",
                   return_value=self.dex_defs):
            return inspect_media_zip(self.file, 13)

    def test_static_candidate_can_be_inspected_without_claiming_installable(self):
        self.write()
        result = self.inspect()
        self.assertEqual(result["moduleId"], "media")
        self.assertEqual(result["minCoreVersionCode"], 13)
        self.assertGreater(result["dexBytes"], 0)

    def test_core_twelve_and_minimum_core_twelve_refused(self):
        self.write()
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            with patch("verify_media_zip_release_pair.dex_class_definitions",
                       return_value=self.dex_defs):
                inspect_media_zip(self.file, 12)
        self.file.unlink()
        self.write({"minCoreVersionCode": 12})
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            self.inspect()

    def test_manifest_entry_class_cannot_be_substituted(self):
        self.write({"entryClass": "java.lang.Runtime"})
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            self.inspect()

    def test_manifest_boolean_cannot_impersonate_version(self):
        self.write({"versionCode": True})
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            self.inspect()

    def test_unexpected_fields_refused(self):
        self.write({"extra": "unexpected"})
        with self.assertRaisesRegex(ReleasePairRejected, "manifest"):
            self.inspect()

    def test_duplicate_casefold_archive_entry_refused(self):
        self.write(extras={"Classes.dex": b"not Dex"})
        with self.assertRaisesRegex(ReleasePairRejected, "duplicate/excess"):
            self.inspect()

    def test_multidex_refused_under_core13(self):
        self.write(extras={"classes2.dex": b"dex\n035\0" + bytes(20)})
        with self.assertRaisesRegex(ReleasePairRejected, "unsupported resource"):
            self.inspect()

    def test_library_resource_arsc_cannot_be_loaded_by_zip(self):
        self.write(extras={"resources.arsc": b"android"})
        with self.assertRaisesRegex(ReleasePairRejected, "unsupported resource"):
            self.inspect()

    def test_extra_untrusted_binary_refused(self):
        self.write(extras={"assets/x.dex": b"unexpected"})
        with self.assertRaisesRegex(ReleasePairRejected, "unsupported resource"):
            self.inspect()

    def test_missing_signature_entries_refused(self):
        self.write(omit=("META-INF/MEDIA.RSA",))
        with self.assertRaisesRegex(ReleasePairRejected, "signed"):
            self.inspect()

    def test_media3_required_class_absence_refused(self):
        self.dex_defs = REQUIRED_DEX - {"Landroidx/media3/ui/PlayerView;"}
        self.write()
        with self.assertRaisesRegex(ReleasePairRejected, "lacks player"):
            self.inspect()

    def test_cannot_embed_core_abi_in_media_zip(self):
        self.dex_defs = REQUIRED_DEX | FORBIDDEN
        self.write()
        with self.assertRaisesRegex(ReleasePairRejected, "Core implementation"):
            self.inspect()


if __name__ == "__main__":
    unittest.main()
