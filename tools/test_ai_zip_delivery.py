"""AI ZIP v1 packaging, source-boundary and Core13 ABI static preflight.

Not an Android compiler, a signed artifact verification or a live model test.
"""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from zip_probe_bundle import build, ENTRY_CLASSES, BundleRejected
from verify_ai_zip_pair import inspect_ai_zip, ReleasePairRejected

DEX_FIXTURE = b"dex\n035\x00" + bytes(112)


class AiZipDeliveryTests(unittest.TestCase):
    @staticmethod
    def read(path: str) -> str:
        return (ROOT / path).read_text(encoding="utf-8")

    def test_ai_zip_entry_uses_fixed_core13_abi_and_exact_three_routes(self):
        entry = self.read("native/android/AiZipEntry.kt")
        screen = self.read("native/android/AiZipScreen.kt")
        core = self.read("native/android/ModuleHostContractV1.kt")
        self.assertIn('package dev.omniflow.modules', entry)
        self.assertIn("ZipHostedModuleEntrypointV1", entry)
        self.assertIn("ZipModuleProviderEntrypointV1", entry)
        self.assertIn('override val moduleId: String = "ai"', entry)
        self.assertIn('OMNIFLOW_HOSTED_V1:ai', entry)
        self.assertIn('setOf("chat", "history", "settings")', entry)
        self.assertIn("RouterAiDraftPortAdapter()", entry)
        self.assertIn('setOf("chat", "history", "settings")', core)
        self.assertIn("HostedModuleScreen(host)", screen)
        self.assertNotIn("FlutterEngine(", screen)
        self.assertNotIn("WebView(", screen)

    def test_ownership_does_not_move_or_change_core_abi(self):
        owners = json.loads(self.read("modules/source_owners.json"))["sources"]
        for name in ("AiZipEntry", "AiZipHistory", "AiZipScreen", "AiZipTransport"):
            self.assertEqual("ai", owners["native/android/" + name + ".kt"])
        for name in ("HostedModuleScreen", "ModuleHostActivity",
                     "ModuleHostContractV1", "OptionalFeaturePorts", "ZipProbeRuntime"):
            self.assertEqual("core", owners["native/android/" + name + ".kt"])
        self.assertIn('"ai"', self.read("modules/build_profiles/ai.json"))

    def test_request_reservation_before_network_and_no_implicit_retry(self):
        history = self.read("native/android/AiZipHistory.kt")
        screen = self.read("native/android/AiZipScreen.kt")
        transport = self.read("native/android/AiZipTransport.kt")
        self.assertIn('write(root) // The complete immutable user input', history)
        self.assertIn("if (!reservation.shouldDispatch)", screen)
        self.assertIn("明确重试", screen)
        self.assertIn("pendingFreshSend = false", screen)
        self.assertIn("AiZipFreshNavigationGrant.take(", screen)
        self.assertIn("clearAllConversations()", screen)
        self.assertIn("vault.clearAll()", screen)
        self.assertIn('pendingRouterId = null', screen)
        self.assertIn("history.finish(reservation", screen)
        self.assertIn("conn.instanceFollowRedirects = false", transport)
        self.assertIn('throw AiZipTransportFailure("STREAM_INCOMPLETE_UNKNOWN")', transport)
        self.assertNotIn("Thread.sleep(", screen)
        self.assertNotIn("retryWhen(", transport)

    def test_secure_storage_and_cross_module_gate(self):
        screen = self.read("native/android/AiZipScreen.kt")
        history = self.read("native/android/AiZipHistory.kt")
        self.assertIn("AndroidKeyStore", history)
        self.assertIn("AES/GCM/NoPadding", history)
        self.assertIn("noBackupFilesDir", history)
        self.assertIn('validateOrigin(origin)', history)
        self.assertIn('ModuleBuildProfile.isInstalled(host, module)', screen)
        self.assertIn('openOptional("notes", "library")', screen)
        self.assertIn('openOptional("actions", "review")', screen)
        self.assertNotIn("ActionBridge(", screen)
        self.assertNotIn("RouterNoteCaptureAdapter(", screen)

    def test_unsigned_ai_container_requires_core13_and_fixed_entry(self):
        with tempfile.TemporaryDirectory() as tmp:
            dex = Path(tmp) / "classes.dex"
            dex.write_bytes(DEX_FIXTURE)
            zip_path = Path(tmp) / "ai.zip"
            result = build(dex, zip_path, version=1, min_core=13, module="ai")
            self.assertTrue(result["unsigned"])
            with zipfile.ZipFile(zip_path) as archive:
                manifest = json.loads(archive.read("module.json"))
                self.assertEqual(ENTRY_CLASSES["ai"], manifest["entryClass"])
                self.assertEqual("ai", manifest["id"])
                self.assertEqual(13, manifest["minCoreVersionCode"])
            with self.assertRaises(ReleasePairRejected):
                inspect_ai_zip(zip_path, 13)  # Cannot mistake unsigned for signed.
            with self.assertRaises(BundleRejected):
                build(dex, Path(tmp) / "old.zip", version=1, min_core=11, module="ai")

    def test_manifest_minimum_allows_core14_but_rejects_core12(self):
        # Structural preflight only: real JAR signature validation remains in verify().
        with tempfile.TemporaryDirectory() as tmp:
            dex = Path(tmp) / "classes.dex"
            dex.write_bytes(DEX_FIXTURE)
            zip_path = Path(tmp) / "ai.zip"
            build(dex, zip_path, version=1, min_core=13, module="ai")
            with zipfile.ZipFile(zip_path, "a") as archive:
                archive.writestr("META-INF/TEST.SF", "fixture")
                archive.writestr("META-INF/TEST.RSA", "fixture")
            self.assertEqual(13, inspect_ai_zip(zip_path, 14)["minCoreVersionCode"])
            with self.assertRaises(ReleasePairRejected):
                inspect_ai_zip(zip_path, 12)

    def test_build_requires_existing_core13_signing_and_cross_dex_checks(self):
        script = self.read("scripts/build_ai_zip_release.ps1")
        self.assertIn("CoreApk", script)
        self.assertIn("OMNIFLOW_RELEASE_", script)
        self.assertIn("OMNIFLOW_TEST_", script)
        self.assertIn("verify_ai_zip_pair.py", script)
        self.assertIn("verify_zip_binary_compatibility.py", script)
        self.assertIn("package_ai_zip.py", script)
        packager = self.read("tools/package_ai_zip.py")
        self.assertIn('min_core=13', packager)
        self.assertIn('module="ai"', packager)
        self.assertIn("Core ABI implementation was bundled", packager)
        self.assertIn("FORBIDDEN", packager)

    def test_source_contains_no_actions_scheduler_or_auto_replay(self):
        for path in ("native/android/AiZipScreen.kt",
                     "native/android/AiZipTransport.kt",
                     "native/android/AiZipHistory.kt"):
            text = self.read(path)
            for forbidden in ("AlarmManager(", "WorkManager(", "startService(", "ActionBridge.execute("):
                self.assertNotIn(forbidden, text)


if __name__ == "__main__":
    unittest.main()
