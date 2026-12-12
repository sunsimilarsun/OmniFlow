"""Focused offline structural tests for the Core 13 Notes ZIP artifact gate.

These do not substitute for Gradle compilation, real JAR signing or Android ART.
"""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from package_notes_zip import REQUIRED, FORBIDDEN, inspect_definitions
from verify_notes_zip_pair import inspect_notes_zip, ReleasePairRejected


class NotesZipPackagingTest(unittest.TestCase):
    def test_exact_entry_and_writer_accepts_no_core_payload(self):
        inspect_definitions(set(REQUIRED) | {
            "Ldev/omniflow/omniflow/content/PrimaryNoteSearchPolicy;",
        })

    def test_missing_entry_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Missing Notes"):
            inspect_definitions(set(REQUIRED) - {
                "Ldev/omniflow/modules/HostedModuleEntry;",
            })

    def test_core_abi_duplicated_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Core ABI"):
            inspect_definitions(set(REQUIRED) | {next(iter(FORBIDDEN))})

    def test_foreign_implementation_is_rejected(self):
        for foreign in (
            "Ldev/omniflow/omniflow/BrowserActivity;",
            "Ldev/omniflow/omniflow/MediaOfflineDownloads;",
            "Ldev/omniflow/omniflow/TodoStore;",
            "Landroidx/room/RoomDatabase;",
        ):
            with self.subTest(foreign=foreign), self.assertRaisesRegex(
                ValueError, "foreign or shared"
            ):
                inspect_definitions(set(REQUIRED) | {foreign})

    def create_manifest_fixture(self, path, **changes):
        manifest = {
            "schemaVersion": 1, "id": "notes", "versionCode": 1,
            "minCoreVersionCode": 13, "interfaceVersion": 1,
            "entryClass": "dev.omniflow.modules.HostedModuleEntry",
        }
        manifest.update(changes)
        with ZipFile(path, "w") as archive:
            archive.writestr("module.json", json.dumps(manifest))
            archive.writestr("classes.dex", b"fake dex for structural fixture only")
            archive.writestr("META-INF/MANIFEST.MF", "Version: 1.0")
            archive.writestr("META-INF/NOTES.SF", "Signature-Version: 1.0")
            archive.writestr("META-INF/NOTES.RSA", b"fixture-not-a-real-signature")

    def test_notes_manifest_accepts_exact_fixed_entry_only(self):
        with TemporaryDirectory() as td:
            path = Path(td) / "notes.zip"
            self.create_manifest_fixture(path)
            info = inspect_notes_zip(path, 13)
            self.assertEqual(info["moduleId"], "notes")
            self.assertEqual(info["entryClass"], "dev.omniflow.modules.HostedModuleEntry")
            self.assertEqual(inspect_notes_zip(path, 14)["minCoreVersionCode"], 13)
            # No cryptographic verification is asserted by this structural test.

    def test_manifest_rejects_wrong_core_and_entry(self):
        with TemporaryDirectory() as td:
            path = Path(td) / "notes.zip"
            self.create_manifest_fixture(path)
            for code in (1, 12):
                with self.subTest(code=code), self.assertRaises(ReleasePairRejected):
                    inspect_notes_zip(path, code)
        with TemporaryDirectory() as td:
            path = Path(td) / "notes.zip"
            self.create_manifest_fixture(path, entryClass="evil.SomeOtherEntry")
            with self.assertRaises(ReleasePairRejected):
                inspect_notes_zip(path, 13)

    def test_manifest_rejects_extra_field(self):
        with TemporaryDirectory() as td:
            path = Path(td) / "notes.zip"
            self.create_manifest_fixture(path, unsafe="unexpected")
            with self.assertRaises(ReleasePairRejected):
                inspect_notes_zip(path, 13)

    def test_manifest_rejects_duplicate_zip_names(self):
        with TemporaryDirectory() as td:
            path = Path(td) / "notes.zip"
            self.create_manifest_fixture(path)
            with ZipFile(path, "a") as archive:
                archive.writestr("MODULE.JSON", b"{}")
            with self.assertRaises(ReleasePairRejected):
                inspect_notes_zip(path, 13)


if __name__ == "__main__":
    unittest.main()
