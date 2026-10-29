#!/usr/bin/env python3
"""Offline Todo ZIP envelope tests; NO APK, signing key, or GitHub Actions."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
from package_todo_zip import package, BundleRejected

DEX_FIXTURE = b"dex\n035\x00" + bytes(112)
REQUIRED = {
    "Ldev/omniflow/modules/HostedModuleEntry;",
    "Ldev/omniflow/omniflow/TodoHostedScreen;",
    "Ldev/omniflow/omniflow/TodoAlarmReceiver;",
    "Ldev/omniflow/omniflow/TodoStore;",
    "Ldev/omniflow/omniflow/NativeTodoSearchPortAdapter;",
    "Ldev/omniflow/omniflow/TodoHomeSourcePortAdapter;",
}


class TodoZipDeliveryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="todo-zip-tests-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.feature = self.root / "feature.aar"
        self.core = self.root / "core.aar"
        self.android = self.root / "android.jar"
        self.compiler = self.root / "d8.jar"
        self.out = self.root / "Todo.zip"
        self.android.write_bytes(b"fixture")
        self.compiler.write_bytes(b"fixture")
        for aar in (self.feature, self.core):
            with zipfile.ZipFile(aar, "w") as z:
                z.writestr("classes.jar", b"fixture")

    @staticmethod
    def simulate_d8(args: list[str], check: bool) -> None:
        if not check:
            raise AssertionError("D8 result MUST be checked")
        assert "--classpath" in args and "--output" in args and "--min-api" in args
        target = Path(args[args.index("--output") + 1])
        target.joinpath("classes.dex").write_bytes(DEX_FIXTURE)

    def test_unsigned_bundle_needs_core13_and_stable_entry(self):
        with mock.patch("package_todo_zip.subprocess.run", side_effect=self.simulate_d8), \
             mock.patch("package_todo_zip.dex_class_definitions", return_value=REQUIRED):
            details = package(self.feature, self.core, self.android,
                              self.compiler, self.out, 2)
        self.assertTrue(details["unsigned"])
        with zipfile.ZipFile(self.out) as jar:
            self.assertEqual(set(jar.namelist()), {"module.json", "classes.dex"})
            manifest = json.loads(jar.read("module.json"))
            self.assertEqual("todo", manifest["id"])
            self.assertEqual(13, manifest["minCoreVersionCode"])
            self.assertEqual(2, manifest["versionCode"])
            self.assertEqual("dev.omniflow.modules.HostedModuleEntry", manifest["entryClass"])

    def test_receiver_absent_is_fatal(self):
        with mock.patch("package_todo_zip.subprocess.run", side_effect=self.simulate_d8), \
             mock.patch("package_todo_zip.dex_class_definitions",
                        return_value=REQUIRED - {"Ldev/omniflow/omniflow/TodoAlarmReceiver;"}):
            with self.assertRaisesRegex(BundleRejected, "incomplete"):
                package(self.feature, self.core, self.android,
                        self.compiler, self.out, 1)
        self.assertFalse(self.out.exists())

    def test_core_host_class_leak_is_fatal(self):
        with mock.patch("package_todo_zip.subprocess.run", side_effect=self.simulate_d8), \
             mock.patch("package_todo_zip.dex_class_definitions",
                        return_value=REQUIRED | {"Ldev/omniflow/omniflow/ModuleHostService;"}):
            with self.assertRaisesRegex(BundleRejected, "leaked"):
                package(self.feature, self.core, self.android,
                        self.compiler, self.out, 1)

    def test_source_owners_and_special_host_contract_do_not_drift(self):
        root = Path(__file__).resolve().parents[1]
        owners = json.loads((root / "modules/source_owners.json").read_text(encoding="utf-8"))
        # Both new classes are provided by the same Todo DEX, not Core.
        table = owners.get("sourceOwners", owners.get("owners", owners))
        self.assertEqual("todo", table["native/android/TodoZipEntry.kt"])
        self.assertEqual("todo", table["native/android/TodoHostedScreen.kt"])
        store = (root / "native/android/TodoStore.kt").read_text(encoding="utf-8")
        self.assertIn('File(app.filesDir, "Tasks")', store)
        self.assertIn("AtomicFile(primaryFile)", store)
        self.assertNotIn("SQLiteOpenHelper", store)
        entry = (root / "native/android/TodoZipEntry.kt").read_text(encoding="utf-8")
        self.assertIn('override val moduleId: String = "todo"', entry)
        self.assertIn("ZipSystemHostedModuleEntrypointV1", entry)
        self.assertIn("createTodoHomePort", entry)
        self.assertIn("createTodoSearchPort", entry)
        self.assertIn("reconcileBounded", entry)
        core_host = (root / "native/android/ModuleHostContractV1.kt").read_text(encoding="utf-8")
        self.assertIn('"todo" to setOf("list", "detail", "reminders")', core_host)
        self.assertIn('"todo" to setOf("reconcile")', core_host)
        self.assertIn('setOf("dev.omniflow.omniflow.TodoAlarmReceiver")', core_host)


if __name__ == "__main__":
    unittest.main()
