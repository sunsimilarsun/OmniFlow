"""Behavior checks for release size/isolation measurements; no Android runtime."""
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from test_verify_module_artifact import dex
from verify_core_release import CoreReleaseRejected, inspect_archive, recover_names, verify_version

CORE_CLASSES = ["Ldev/omniflow/omniflow/" + name + ";" for name in (
    "RouterEntryActivity", "MainActivity", "BrowserHostActivity", "HostedBrowserScreen",
    "ZipBrowserEntrypoint", "ZipProbeEntrypoint", "ModuleHostActivity", "ModuleHostService",
    "ZipModuleProviderEntrypointV1")]


class CoreReleaseTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "core.apk"

    def apk(self, classes=None, extra=None, modules=None):
        with zipfile.ZipFile(self.path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("AndroidManifest.xml", b"fixture")
            archive.writestr("classes.dex", dex(classes or CORE_CLASSES))
            for name in ("libflutter.so", "libapp.so"):
                archive.writestr("lib/arm64-v8a/" + name, b"library" * 10)
            archive.writestr("assets/omniflow/module_profile.json", json.dumps({
                "schemaVersion": 1, "profile": "core", "installedModules": modules or []}))
            for name, data in (extra or {}).items():
                archive.writestr(name, data)
        return self.path

    def test_actual_sizes_and_classes_are_reported(self):
        result = inspect_archive(self.apk(), mapping="", forbidden=set())
        self.assertEqual(result["dexDefinedClasses"], len(CORE_CLASSES))
        self.assertEqual(result["sizeBreakdown"]["native"]["uncompressedBytes"], 140)
        self.assertGreater(result["sizeBreakdown"]["native"]["compressedBytes"], 0)
        self.assertEqual(result["optionalImplementationClasses"], [])

    def test_version_bump_rejects_old_stage_or_old_apk(self):
        source = "name: omniflow\nversion: 0.3.3+12\n"
        current = {"androidVersionName": "0.3.3", "androidVersionCode": 12}
        verify_version(12, current, source)
        with self.assertRaisesRegex(CoreReleaseRejected, "Staged version"):
            verify_version(12, {"androidVersionName": "0.3.2", "androidVersionCode": 11}, source)
        with self.assertRaisesRegex(CoreReleaseRejected, "Actual APK"):
            verify_version(11, current, source)

    def test_obfuscated_optional_class_is_rejected(self):
        mapping = "dev.omniflow.omniflow.BrowserActivity -> a.b:\n"
        with self.assertRaisesRegex(CoreReleaseRejected, "Optional implementation"):
            inspect_archive(self.apk(CORE_CLASSES + ["La/b;"]), mapping=mapping,
                            forbidden={"Ldev/omniflow/omniflow/BrowserActivity"})

    def test_shared_mapping_retains_all_original_owners(self):
        result = recover_names({"La/b;"}, "core.One -> a.b:\nfeature.Two -> a.b:\n")
        self.assertTrue({"Lcore/One;", "Lfeature/Two;"}.issubset(result))

    def test_duplicate_dex_implementation_is_rejected(self):
        with self.assertRaisesRegex(CoreReleaseRejected, "Duplicate class"):
            inspect_archive(self.apk(extra={"classes2.dex": dex(CORE_CLASSES)}), mapping="", forbidden=set())

    def test_private_http_runtime_and_debug_payload_are_rejected(self):
        with self.assertRaisesRegex(CoreReleaseRejected, "Optional implementation"):
            inspect_archive(self.apk(CORE_CLASSES + ["Lokhttp3/Client;"]), mapping="", forbidden=set())
        with self.assertRaisesRegex(CoreReleaseRejected, "Debug Flutter"):
            inspect_archive(self.apk(extra={"assets/flutter_assets/kernel_blob.bin": b"kernel"}), mapping="", forbidden=set())

    def test_core_plugin_okio_is_measured_without_claiming_browser_leak(self):
        result = inspect_archive(self.apk(CORE_CLASSES + ["Lokio/Buffer;"]), mapping="", forbidden=set())
        self.assertEqual(result["dependencyClassCounts"]["okio"], 1)

    def test_nonempty_core_profile_is_rejected(self):
        with self.assertRaisesRegex(CoreReleaseRejected, "empty Core"):
            inspect_archive(self.apk(modules=["browser"]), mapping="", forbidden=set())

    def test_obfuscated_host_abi_is_rejected_even_if_mapping_identifies_it(self):
        classes = ["La/b;" if name.endswith("/HostedBrowserScreen;") else name for name in CORE_CLASSES]
        with self.assertRaisesRegex(CoreReleaseRejected, "binary names"):
            inspect_archive(self.apk(classes), mapping="dev.omniflow.omniflow.HostedBrowserScreen -> a.b:\n", forbidden=set())

    def test_additional_source_linked_core_abi_must_keep_binary_name(self):
        with self.assertRaisesRegex(CoreReleaseRejected, "Source-linked ZIP ABI"):
            inspect_archive(self.apk(), mapping="", forbidden=set(),
                            expected_abi={"Ldev/omniflow/omniflow/NativeRouteStore;"})


if __name__ == "__main__":
    unittest.main()
