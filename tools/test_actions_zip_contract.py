#!/usr/bin/env python3
"""Actions ZIP source/build boundary checks; runnable without Android SDK."""
from pathlib import Path
import json
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from zip_probe_bundle import build, BundleRejected


class ActionsZipContractTest(unittest.TestCase):
    def native(self, name: str) -> str:
        return (ROOT / "native/android/actions_zip" / name).read_text(encoding="utf-8")

    def test_core_fixed_entry_is_exact(self):
        entry = self.native("HostedModuleEntry.kt")
        self.assertIn("package dev.omniflow.modules", entry)
        self.assertIn("class HostedModuleEntry : ZipHostedModuleEntrypointV1", entry)
        self.assertIn('override val moduleId: String get() = "actions"', entry)
        self.assertIn("OMNIFLOW_HOSTED_V1:actions", entry)
        for route in ('"review"', '"runs"', '"flows"', '"reconcile"'):
            self.assertIn(route, entry)

    def test_no_ai_or_flutter_execution_inside_zip(self):
        files = sorted((ROOT / "native/android/actions_zip").glob("*.kt"))
        self.assertEqual(5, len(files))
        joined = "\n".join(p.read_text(encoding="utf-8") for p in files)
        for forbidden in ("ActionAiPlanner", "MethodChannel(", "FlutterEngine(",
                          "Runtime.getRuntime()", "DexClassLoader(", "evaluateJavascript(",
                          "ACTION_PROCESS_TEXT", "TodoStore(", "DocumentsWorkspace("):
            self.assertNotIn(forbidden, joined)
        self.assertIn("reserve(", joined)
        self.assertIn("executeAfterReserve(", joined)
        self.assertIn("ALREADY_CONSUMED", joined)
        self.assertIn("RESERVED_NO_REPLY", joined)
        self.assertIn("USER_MARKED_COMPLETED", joined)

    def test_zip_manifest_is_core13_generic_host(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            dex = root / "classes.dex"
            dex.write_bytes(b"dex\n035\x00" + b"\x00" * 16)
            zip_path = root / "actions.zip"
            info = build(dex, zip_path, version=1, min_core=13, module="actions")
            self.assertTrue(info["unsigned"])
            with zipfile.ZipFile(zip_path) as z:
                manifest = json.loads(z.read("module.json"))
                self.assertEqual("actions", manifest["id"])
                self.assertEqual("dev.omniflow.modules.HostedModuleEntry",
                                 manifest["entryClass"])
                self.assertEqual(13, manifest["minCoreVersionCode"])
            with self.assertRaises(BundleRejected):
                build(dex, root / "invalid.zip", version=1, min_core=11, module="actions")

    def test_zip_packager_refuses_legacy_bridge(self):
        script = (ROOT / "tools/package_actions_zip.py").read_text(encoding="utf-8")
        self.assertIn("ActionBridge", script)
        self.assertIn("HostedModuleScreen", script)
        self.assertIn("ActionAiPlanner", script)
        build_script = (ROOT / "scripts/build_actions_zip.ps1").read_text(encoding="utf-8")
        self.assertIn("UseDebugSigning", build_script)
        self.assertIn("CoreApk", build_script)
        self.assertIn("Remove-Item", build_script)
        self.assertNotIn("workflow_dispatch", build_script)


if __name__ == "__main__":
    unittest.main()
