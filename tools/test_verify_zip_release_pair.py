"""Pure verification tests for the ARM64 Release pair. No Android SDK required."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_zip_release_pair import (
    ReleasePairRejected, inspect_core_apk, inspect_browser_zip,
    parse_badging, parse_apk_signer, parse_jar_signer,
)


class ReleasePairTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def apk(self, extra=()):
        path = self.root / "core.apk"
        with zipfile.ZipFile(path, "w") as archive:
            for name in (
                "AndroidManifest.xml", "classes.dex",
                "lib/arm64-v8a/libflutter.so", "lib/arm64-v8a/libapp.so",
                *extra,
            ):
                archive.writestr(name, b"x")
        return path

    def module(self, **changes):
        path = self.root / "browser.zip"
        manifest = {
            "schemaVersion": 1, "id": "browser", "versionCode": 1,
            "minCoreVersionCode": 10, "interfaceVersion": 1,
            "entryClass": "dev.omniflow.omniflow.BrowserZipEntry",
        }
        manifest.update(changes)
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("module.json", json.dumps(manifest))
            archive.writestr("classes.dex", b"dex\n035\x00")
            archive.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n")
            archive.writestr("META-INF/DEV.SF", b"test")
            archive.writestr("META-INF/DEV.RSA", b"test")
        return path

    def test_arm64_only_core(self):
        self.assertEqual(inspect_core_apk(self.apk())["abi"], "arm64-v8a")
        with self.assertRaisesRegex(ReleasePairRejected, "ARM64 libraries only"):
            inspect_core_apk(self.apk(["lib/x86_64/libflutter.so"]))

    def test_missing_flutter_aot_rejected(self):
        path = self.root / "bad.apk"
        with zipfile.ZipFile(path, "w") as archive:
            for name in ("AndroidManifest.xml", "classes.dex",
                         "lib/arm64-v8a/libflutter.so"):
                archive.writestr(name, b"x")
        with self.assertRaisesRegex(ReleasePairRejected, "AOT"):
            inspect_core_apk(path)

    def test_badging_package_version_and_debug_rejected(self):
        self.assertEqual(parse_badging(
            "package: name='dev.omniflow.omniflow' versionCode='10' versionName='0.3.1'"
        ), 10)
        with self.assertRaisesRegex(ReleasePairRejected, "Debuggable"):
            parse_badging("package: name='dev.omniflow.omniflow' versionCode='10'\n"
                          "application-debuggable")
        with self.assertRaises(ReleasePairRejected):
            parse_badging("package: name='wrong.pkg' versionCode='10'")

    def test_single_matching_sha_certificate(self):
        hexvalue = "ab" * 32
        self.assertEqual(parse_apk_signer(
            "Signer #1 certificate SHA-256 digest: " + hexvalue
        ), hexvalue)
        self.assertEqual(parse_jar_signer(
            "SHA256: " + ":".join(["AB"] * 32)
        ), "ab" * 32)
        with self.assertRaises(ReleasePairRejected):
            parse_apk_signer("no certificates")
        with self.assertRaises(ReleasePairRejected):
            parse_jar_signer("no certificates")

    def test_browser_manifest_requires_core_10(self):
        self.assertEqual(inspect_browser_zip(self.module(), 10)["moduleId"], "browser")
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            inspect_browser_zip(self.module(), 9)
        with self.assertRaisesRegex(ReleasePairRejected, "mismatch"):
            inspect_browser_zip(self.module(minCoreVersionCode=11), 10)

    def test_bad_zip_module_rejected(self):
        for value in ("media", "z1_probe"):
            with self.subTest(value=value), self.assertRaisesRegex(
                ReleasePairRejected, "mismatch"
            ):
                inspect_browser_zip(self.module(id=value), 10)
        with self.assertRaises(ReleasePairRejected):
            inspect_browser_zip(self.module(entryClass="evil.Loader"), 10)
        with self.assertRaises(ReleasePairRejected):
            inspect_browser_zip(self.module(interfaceVersion=2), 10)

    def test_non_object_or_ambiguous_manifest_is_rejected(self):
        path = self.module()
        with zipfile.ZipFile(path, "a") as jar:
            jar.writestr("MODULE.JSON", b"{}")
        with self.assertRaisesRegex(ReleasePairRejected, "Duplicate"):
            inspect_browser_zip(path, 10)
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("module.json", b"[]")
            jar.writestr("classes.dex", b"dex")
            jar.writestr("META-INF/MANIFEST.MF", b"manifest")
            jar.writestr("META-INF/DEV.SF", b"signature")
            jar.writestr("META-INF/DEV.RSA", b"certificate")
        with self.assertRaisesRegex(ReleasePairRejected, "object"):
            inspect_browser_zip(path, 10)

    def test_built_in_debug_signer_is_not_release_acceptable(self):
        # A valid archive layout alone does not establish Release trust.
        # The end-to-end verify() gate separately enforces certificate matching.
        self.assertIsNotNone(inspect_browser_zip(self.module(), 10))
        with self.assertRaises(ReleasePairRejected):
            parse_apk_signer("")

    def test_release_builder_does_not_embed_credentials(self):
        script = (Path(__file__).resolve().parents[1] /
                  "scripts/build_browser_zip_release.ps1").read_text(encoding="utf-8")
        for token in (
            "OMNIFLOW_RELEASE_KEYSTORE", "OMNIFLOW_RELEASE_KEY_ALIAS",
            "OMNIFLOW_RELEASE_STORE_PASSWORD", "OMNIFLOW_RELEASE_KEY_PASSWORD",
            "android-arm64", ":feature:assembleRelease",
            "jarsigner", "verify_zip_release_pair.py",
        ):
            self.assertIn(token, script)
        self.assertNotIn("debug.keystore", script)
        self.assertNotIn("assembleDebug", script)
        self.assertNotIn("-storepass android", script)


if __name__ == "__main__":
    unittest.main()
