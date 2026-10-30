"""RSS Core13 ZIP development contract tests (Python standard library only).

Static and unsigned-container checks are intentionally distinct from Android
compilation, JAR signing, APK/DEX ABI inspection, and device execution.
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
from zip_probe_bundle import build, ENTRY_CLASSES


class RssZipContractTests(unittest.TestCase):
    def test_core13_fixed_routes_and_job(self):
        core = (ROOT / "native/android/ModuleHostContractV1.kt").read_text(encoding="utf-8")
        self.assertIn('"rss" to setOf("feeds", "article", "sources", "cards")', core)
        self.assertIn('"rss" to setOf("refresh")', core)
        entry = (ROOT / "native/android/RssZipEntry.kt").read_text(encoding="utf-8")
        self.assertIn("package dev.omniflow.modules", entry)
        self.assertIn("class HostedModuleEntry : ZipHostedModuleEntrypointV1", entry)
        self.assertIn('override val moduleId: String get() = "rss"', entry)
        self.assertIn('"OMNIFLOW_HOSTED_V1:rss"', entry)
        self.assertIn('if (action == "refresh")', entry)
        self.assertEqual(ENTRY_CLASSES["rss"], "dev.omniflow.modules.HostedModuleEntry")

    def test_actual_native_sources_are_attributed_only_to_rss(self):
        owners = json.loads((ROOT / "modules/source_owners.json").read_text(
            encoding="utf-8"))["sources"]
        required = ("RssDomain", "RssStateStore", "RssRefresh",
                    "RssNativeScreen", "RssZipEntry")
        for name in required:
            path = "native/android/" + name + ".kt"
            self.assertEqual(owners[path], "rss")
            self.assertTrue((ROOT / path).is_file())
        native = "\n".join((ROOT / ("native/android/" + name + ".kt")).read_text(
            encoding="utf-8") for name in required)
        self.assertNotIn("import android.webkit.WebView", native)
        self.assertNotIn("import androidx.media3", native)
        self.assertNotIn("FlutterEngine", native)
        self.assertNotIn("DexClassLoader", native)
        self.assertNotIn("BrowserScreen(", native)
        self.assertNotIn("DocumentsWorkspace(", native)
        self.assertIn("OptionalFeaturePorts.notes(app)", native)
        self.assertIn('ModulePreferences.isEnabled(host, "browser")', native)
        self.assertIn('ModulePreferences.isEnabled(host, "notes")', native)
        self.assertIn("Intent.ACTION_SEND", native)

    def test_signed_zip_is_built_from_real_aar_not_dart_or_core_abi(self):
        packer = (ROOT / "tools/package_rss_zip.py").read_text(encoding="utf-8")
        self.assertIn('archive.read("classes.jar")', packer)
        self.assertIn("dex_class_definitions", packer)
        self.assertIn('module="rss"', packer)
        self.assertIn("min_core=13", packer)
        self.assertIn('"classes.dex"', packer)
        self.assertIn("FORBIDDEN_DEFINITIONS", packer)
        powershell = (ROOT / "scripts/build_rss_zip.ps1").read_text(encoding="utf-8")
        self.assertIn("--module rss", powershell)
        self.assertIn("Core13Apk", powershell)
        self.assertIn("jarsigner -verify", powershell)
        self.assertIn("verify_zip_binary_compatibility.py", powershell)
        self.assertNotIn("workflow_dispatch", powershell)
        self.assertNotIn("gh workflow run", powershell)

    def test_rss_zip_manifest_and_entry_allowlist(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            fake = root / "stub.dex"
            # Packaging structural test, not executable dex validation.
            fake.write_bytes(b"dex\n035\x00" + bytes(256))
            bundle = root / "rss-unsigned.jar"
            report = build(fake, bundle, version=1, min_core=13, module="rss")
            self.assertTrue(report["unsigned"])
            with zipfile.ZipFile(bundle) as jar:
                manifest = json.loads(jar.read("module.json"))
                self.assertEqual(set(jar.namelist()), {"module.json", "classes.dex"})
            self.assertEqual(manifest, {
                "schemaVersion": 1, "id": "rss", "versionCode": 1,
                "minCoreVersionCode": 13, "interfaceVersion": 1,
                "entryClass": "dev.omniflow.modules.HostedModuleEntry",
            })

    def test_data_safety_and_native_behavior_are_explicit(self):
        store = (ROOT / "native/android/RssStateStore.kt").read_text(encoding="utf-8")
        refresh = (ROOT / "native/android/RssRefresh.kt").read_text(encoding="utf-8")
        domain = (ROOT / "native/android/RssDomain.kt").read_text(encoding="utf-8")
        for required in ("AtomicFile", "SUBSCRIPTION_DUPLICATE", "sourceId",
                         "revision", "read", "favorites"):
            self.assertIn(required, store)
        for required in ("SSRF_BLOCKED", "DNS_TIMEOUT", "REDIRECT_BLOCKED",
                         "MAX_BYTES = 512 * 1024", "RATE_LIMITED",
                         "CANCELLED", "NETWORK_FAILED", "RssNetwork::fetch"):
            self.assertIn(required, refresh)
        for required in ("OPML_TOO_MANY", "XML_INVALID_OR_UNSAFE",
                         "DOCTYPE|ENTITY", "decodeFeed", "decodeOpml",
                         "cleanHtml", "publicHttps"):
            self.assertIn(required, domain)
        self.assertIn("retryAt", store)
        self.assertIn("inFlight", store)
        self.assertIn("saveCache", store)
        self.assertNotIn("Log.", refresh)

    def test_jvm_test_sources_are_delivered_for_actual_gradle_run(self):
        for name in ("RssDomainTest.kt", "RssStateStoreTest.kt",
                     "RssEntrypointTest.kt"):
            self.assertTrue((ROOT / "native/android/test" / name).is_file())
        self.assertIn("testDebugUnitTest", (ROOT / "scripts/build_rss_zip.ps1")
                      .read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
