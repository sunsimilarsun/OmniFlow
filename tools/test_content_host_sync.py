#!/usr/bin/env python3
"""Filesystem behaviour tests, not Android/Room compilation evidence."""
from __future__ import annotations
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("content_sync", ROOT / "scripts/sync_content_sources.py")
sync = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(sync)


class ContentHostSyncTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="content host ")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / "android/app/src/main").mkdir(parents=True)
        self.source("native/android/content/ContentContract.kt", "object ContentContract")
        self.source("native/android/content/CjkTokenCodec.kt", "object CjkTokenCodec")
        for name in sync.TEST_FILES:
            self.source("native/android/test/" + name, "class " + name[:-3])

    def source(self, path, body, package=sync.PACKAGE):
        p = self.root / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text("package " + package + "\n\n" + body + "\n", encoding="utf-8")
        return p

    def output(self, name="ContentContract.kt", test=False):
        return self.root / "android" / (sync.TEST if test else sync.MAIN) / name

    def apply(self):
        return sync.synchronize(self.root, True)

    def snapshot(self):
        return {p.relative_to(self.root).as_posix(): p.read_bytes()
                for p in self.root.rglob("*") if p.is_file() and not p.is_symlink()}

    def test_default_plan_has_zero_writes(self):
        before = self.snapshot()
        report = sync.synchronize(self.root)
        self.assertEqual(report["source_count"], len(sync.TEST_FILES) + 2)
        self.assertEqual(before, self.snapshot())
        self.assertFalse((self.root / "android/.omniflow").exists())

    def test_first_apply_copies_main_and_test_separately(self):
        self.apply()
        self.assertTrue(self.output().exists())
        self.assertTrue(self.output("ContentContractTest.kt", True).exists())
        self.assertFalse(self.output("ContentContractTest.kt").exists())

    def test_schema_fixture_never_enters_production(self):
        schema = self.root / "native/android/content/schema"
        schema.mkdir()
        (schema / "reference.sql").write_text("CREATE TABLE private_data (x);", encoding="utf-8")
        (schema / "vectors.json").write_text("{}", encoding="utf-8")
        self.apply()
        self.assertFalse((self.output().parent / "schema").exists())

    def test_recursive_package_preserves_structure(self):
        self.source("native/android/content/nested/Extra.kt", "class Extra", sync.PACKAGE + ".nested")
        self.apply()
        self.assertTrue(self.output("nested/Extra.kt").exists())

    def test_idempotent_run_keeps_bytes_and_mtime(self):
        self.apply()
        before = self.snapshot()
        stamp = self.output().stat().st_mtime_ns
        self.assertTrue(self.apply()["in_sync"])
        self.assertEqual(before, self.snapshot())
        self.assertEqual(stamp, self.output().stat().st_mtime_ns)

    def test_owned_source_can_be_updated(self):
        self.apply()
        self.source("native/android/content/ContentContract.kt", "object ContentContract { val n = 2 }")
        self.apply()
        self.assertIn("val n = 2", self.output().read_text(encoding="utf-8"))

    def test_unknown_local_edit_is_preserved(self):
        self.apply()
        self.output().write_text("local user edit", encoding="utf-8")
        before = self.snapshot()
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(before, self.snapshot())

    def test_existing_identical_output_can_be_adopted(self):
        self.output().parent.mkdir(parents=True)
        self.output().write_bytes((self.root / "native/android/content/ContentContract.kt").read_bytes())
        self.apply()
        self.assertTrue(sync.synchronize(self.root)["in_sync"])

    def test_existing_different_output_not_overwritten(self):
        self.output().parent.mkdir(parents=True)
        self.output().write_text("unknown existing source", encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(self.output().read_text(encoding="utf-8"), "unknown existing source")

    def test_bad_package_rejected_before_any_copy(self):
        self.source("native/android/content/Bad.kt", "object Bad", "wrong.package")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertFalse(self.output().exists())

    def test_nested_wrong_package_rejected(self):
        self.source("native/android/content/nested/Bad.kt", "object Bad")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_testlike_file_in_production_rejected(self):
        self.source("native/android/content/AccidentalTest.kt", "class AccidentalTest")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_kotlin_in_schema_rejected(self):
        self.source("native/android/content/schema/Hidden.kt", "object Hidden", sync.PACKAGE + ".schema")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_missing_required_test_rejected(self):
        (self.root / "native/android/test/ContentContractTest.kt").unlink()
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_removed_source_never_silently_deleted(self):
        self.apply()
        (self.root / "native/android/content/CjkTokenCodec.kt").unlink()
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertTrue(self.output("CjkTokenCodec.kt").exists())

    def test_verified_retired_room_generated_source_is_removed(self):
        obsolete = "ContentDatabase.kt"
        source = self.source("native/android/content/" + obsolete, "class ContentDatabase")
        self.apply()
        target = self.output(obsolete)
        self.assertTrue(target.is_file())
        source.unlink()
        before = sync.synchronize(self.root)
        self.assertIn(sync.MAIN + obsolete, before["retired_paths"])
        self.assertTrue(target.exists())  # Plan never mutates.
        applied = self.apply()
        self.assertIn(sync.MAIN + obsolete, applied["retired_paths"])
        self.assertFalse(target.exists())
        self.assertTrue(sync.synchronize(self.root)["in_sync"])

    def test_modified_retired_generated_source_is_preserved(self):
        obsolete = "ContentDatabase.kt"
        source = self.source("native/android/content/" + obsolete, "class ContentDatabase")
        self.apply()
        target = self.output(obsolete)
        target.write_text("local edit", encoding="utf-8")
        source.unlink()
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual("local edit", target.read_text(encoding="utf-8"))

    def test_missing_owned_target_is_restored(self):
        self.apply()
        self.output().unlink()
        self.apply()
        self.assertTrue(self.output().exists())

    def test_unknown_compiled_output_refuses(self):
        self.apply()
        self.output("Foreign.kt").write_text("// owned by another developer", encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertTrue(self.output("Foreign.kt").exists())

    def test_unrelated_router_and_media_untouched(self):
        for name in ("RouterEntryActivity.kt", "MediaPlayerActivity.kt", "HomeLayoutStore.kt"):
            path = self.output().parent.parent / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("unrelated", encoding="utf-8")
        before = {p: p.read_bytes() for p in self.output().parent.parent.glob("*.kt")}
        self.apply()
        self.assertEqual(before, {p: p.read_bytes() for p in before})

    def test_incorrect_ledger_version_refuses(self):
        self.apply()
        p = self.root / "android" / sync.LEDGER
        data = json.loads(p.read_text(encoding="utf-8")); data["schema_version"] = 2
        p.write_text(json.dumps(data), encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_ledger_rejects_duplicate_keys(self):
        p = self.root / "android" / sync.LEDGER; p.parent.mkdir()
        p.write_text('{"schema_version":1,"schema_version":1,"files":{}}', encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_ledger_cannot_own_outside_path(self):
        p = self.root / "android" / sync.LEDGER; p.parent.mkdir()
        p.write_text(json.dumps({"schema_version": 1, "files": {"../outside.kt": "a" * 64}}), encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_case_collision_refused(self):
        if os.name == "nt":
            self.skipTest("case-insensitive volume")
        self.source("native/android/content/contentcontract.kt", "class lower")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_bom_source_preserved(self):
        p = self.root / "native/android/content/ContentContract.kt"
        p.write_bytes(b"\xef\xbb\xbf" + p.read_bytes())
        self.apply()
        self.assertEqual(p.read_bytes(), self.output().read_bytes())

    def test_crlf_source_preserved(self):
        p = self.root / "native/android/content/ContentContract.kt"
        p.write_bytes(p.read_bytes().replace(b"\n", b"\r\n"))
        self.apply()
        self.assertEqual(p.read_bytes(), self.output().read_bytes())

    def test_source_size_budget_refused(self):
        with patch.object(sync, "MAX_FILE", 8):
            with self.assertRaises(sync.Refused):
                self.apply()

    def test_total_budget_refused(self):
        with patch.object(sync, "MAX_TOTAL", 80):
            with self.assertRaises(sync.Refused):
                self.apply()

    def test_file_count_budget_refused(self):
        with patch.object(sync, "MAX_FILES", 3):
            with self.assertRaises(sync.Refused):
                self.apply()

    def test_concurrent_lock_not_deleted(self):
        lock = self.root / "android/.omniflow/content-sync.lock"
        lock.parent.mkdir(); lock.write_text("other process", encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(lock.read_text(encoding="utf-8"), "other process")

    def test_copy_interruption_is_retryable_without_reset(self):
        original = sync.atomic_write
        count = 0
        def fail_after_one(root, relative, content, expected):
            nonlocal count
            count += 1
            if count == 2:
                raise OSError("injected I/O interruption")
            return original(root, relative, content, expected)
        with patch.object(sync, "atomic_write", fail_after_one):
            with self.assertRaises(OSError):
                self.apply()
        self.assertFalse((self.root / "android/.omniflow/content-sync.lock").exists())
        self.apply()
        self.assertTrue(sync.synchronize(self.root)["in_sync"])

    def test_ledger_interruption_is_retryable(self):
        original = sync.atomic_write
        def fail_ledger(root, relative, content, expected):
            if relative == sync.LEDGER:
                raise OSError("ledger write interruption")
            return original(root, relative, content, expected)
        with patch.object(sync, "atomic_write", fail_ledger):
            with self.assertRaises(OSError):
                self.apply()
        self.apply()
        self.assertTrue(sync.synchronize(self.root)["in_sync"])

    def test_compare_before_replace_detects_race(self):
        self.apply()
        with self.assertRaises(sync.Refused):
            sync.atomic_write(self.root / "android", sync.MAIN + "ContentContract.kt", b"replacement", "0" * 64)
        self.assertNotEqual(self.output().read_bytes(), b"replacement")
        self.assertEqual(list(self.output().parent.glob(".omniflow-sync-*")), [])

    def test_no_host_is_created(self):
        import shutil
        shutil.rmtree(self.root / "android")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertFalse((self.root / "android").exists())

    def test_missing_production_directory_refused(self):
        import shutil
        shutil.rmtree(self.root / "native/android/content")
        with self.assertRaises(sync.Refused):
            self.apply()

    @unittest.skipUnless(os.name != "nt", "POSIX symlink fixture")
    def test_source_symlink_refused(self):
        (self.root / "native/android/content/Link.kt").symlink_to(self.root / "native/android/content/ContentContract.kt")
        with self.assertRaises(sync.Refused):
            self.apply()

    @unittest.skipUnless(os.name != "nt", "POSIX symlink fixture")
    def test_target_symlink_refused(self):
        self.output().parent.mkdir(parents=True)
        external = self.root / "external"; external.write_text("keep", encoding="utf-8")
        self.output().symlink_to(external)
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(external.read_text(encoding="utf-8"), "keep")

    @unittest.skipUnless(os.name != "nt", "POSIX hardlink fixture")
    def test_target_hardlink_refused(self):
        self.output().parent.mkdir(parents=True)
        external = self.root / "external"; external.write_text("keep", encoding="utf-8")
        os.link(external, self.output())
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(external.read_text(encoding="utf-8"), "keep")

    def test_check_exit_code_distinguishes_drift(self):
        args = [sys.executable, str(ROOT / "scripts/sync_content_sources.py"), "--project", str(self.root), "--check"]
        self.assertEqual(subprocess.run(args, capture_output=True).returncode, 3)
        self.apply()
        self.assertEqual(subprocess.run(args, capture_output=True).returncode, 0)

    def test_unmapped_java_source_refuses(self):
        self.source("native/android/content/Surprise.java", "class Surprise {}")
        with self.assertRaises(sync.Refused):
            self.apply()

    def test_old_flat_test_copy_refuses_without_deleting(self):
        flat = self.output("ContentContractTest.kt", True).parent.parent / "ContentContractTest.kt"
        flat.parent.mkdir(parents=True); flat.write_text("old manual flat test", encoding="utf-8")
        with self.assertRaises(sync.Refused):
            self.apply()
        self.assertEqual(flat.read_text(encoding="utf-8"), "old manual flat test")

    def test_cli_refusal_is_nonzero(self):
        self.source("native/android/content/Wrong.kt", "object Wrong", "wrong")
        result = subprocess.run([sys.executable, str(ROOT / "scripts/sync_content_sources.py"),
                                 "--project", str(self.root), "--apply"], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertIn("REFUSED", result.stderr)


if __name__ == "__main__":
    unittest.main()
