"""Z1 ZIP probe tests. No APK, Android device, Flutter or Actions required."""
from __future__ import annotations

import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import zipfile

from zip_probe_bundle import BundleRejected, build

ROOT = Path(__file__).resolve().parents[1]
DEX_FIXTURE = b"dex" + bytes((10,)) + b"035" + bytes((0,)) + bytes(112)


class ZipProbePackageTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.dex = self.dir / "classes.dex"
        self.dex.write_bytes(DEX_FIXTURE)

    def test_unsigned_package_is_bounded_and_not_claimed_installed(self):
        target = self.dir / "z1-unsigned.jar"
        record = build(self.dex, target, version=2, min_core=9)
        self.assertTrue(record["unsigned"])
        self.assertEqual(record["module"], "z1_probe")
        with zipfile.ZipFile(target) as jar:
            self.assertEqual(jar.namelist(), ["module.json", "classes.dex"])
            self.assertEqual(jar.read("classes.dex"), DEX_FIXTURE)
            manifest = json.loads(jar.read("module.json"))
            self.assertEqual(manifest, {
                "schemaVersion": 1,
                "id": "z1_probe",
                "versionCode": 2,
                "minCoreVersionCode": 9,
                "interfaceVersion": 1,
                "entryClass": "dev.omniflow.z1.ProbeEntry",
            })
        with self.assertRaises(BundleRejected):
            build(self.dex, target, version=3, min_core=9)

    def test_rejects_missing_invalid_and_oversize_dex(self):
        target = self.dir / "out.jar"
        with self.assertRaises(BundleRejected):
            build(self.dir / "missing.dex", target, version=1, min_core=1)
        self.assertFalse(target.exists())
        self.dex.write_bytes(b"PK" + bytes(110))
        with self.assertRaises(BundleRejected):
            build(self.dex, target, version=1, min_core=1)
        self.dex.write_bytes(DEX_FIXTURE)
        with self.assertRaises(BundleRejected):
            build(self.dex, target, version=0, min_core=1)
        with self.assertRaises(BundleRejected):
            build(self.dex, target, version=1, min_core=0)
        with self.dex.open("wb") as output:
            output.truncate(12 * 1024 * 1024 + 1)
        with self.assertRaises(BundleRejected):
            build(self.dex, target, version=1, min_core=1)

    def test_jarsigner_generates_standard_signed_jar(self):
        if not shutil.which("keytool") or not shutil.which("jarsigner"):
            self.skipTest("JDK signing tools not installed")
        target = self.dir / "signed.jar"
        build(self.dex, target, version=1, min_core=9)
        keystore = self.dir / "test-only.jks"
        creation = subprocess.run([
            "keytool", "-genkeypair", "-alias", "androiddebugkey",
            "-keystore", str(keystore), "-storepass", "android",
            "-keypass", "android", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=Z1 Test, O=OmniFlow, C=CN", "-validity", "7",
            "-noprompt",
        ], capture_output=True, text=True, timeout=60)
        self.assertEqual(creation.returncode, 0, creation.stderr)
        signing = subprocess.run([
            "jarsigner", "-keystore", str(keystore), "-storepass", "android",
            "-keypass", "android", "-digestalg", "SHA-256",
            "-sigalg", "SHA256withRSA", str(target), "androiddebugkey",
        ], capture_output=True, text=True, timeout=60)
        self.assertEqual(signing.returncode, 0, signing.stderr)
        with zipfile.ZipFile(target) as jar:
            names = jar.namelist()
            self.assertTrue(any(name.startswith("META-INF/") and name.endswith(".SF")
                                for name in names))
            self.assertTrue(any(name.startswith("META-INF/") and name.endswith(".RSA")
                                for name in names))
            self.assertEqual(json.loads(jar.read("module.json"))["id"], "z1_probe")
        checked = subprocess.run(["jarsigner", "-J-Duser.language=en", "-J-Duser.country=US", "-verify", str(target)],
                                 capture_output=True, text=True, timeout=60)
        self.assertEqual(checked.returncode, 0, checked.stdout + checked.stderr)
        self.assertIn("jar verified", checked.stdout)


class ZipProbeWiringTest(unittest.TestCase):
    def test_core_owns_signed_zip_code_and_no_apk_install_permission_is_needed(self):
        owners = json.loads((ROOT / "modules/source_owners.json")
                            .read_text(encoding="utf-8"))["sources"]
        for filename in ("ZipProbePolicy.kt", "ZipProbeRuntime.kt",
                         "ZipProbeInstallActivity.kt", "ZipProbeOperation.kt"):
            self.assertEqual(owners["native/android/" + filename], "core")
            for script in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
                self.assertIn(filename, (ROOT / script).read_text(encoding="utf-8"))
        runtime = (ROOT / "native/android/ZipProbeRuntime.kt").read_text(encoding="utf-8")
        self.assertIn("JarFile(signedJar, true)", runtime)
        self.assertIn("entry.codeSigners", runtime)
        self.assertIn("apkContentsSigners", runtime)
        self.assertIn("DexClassLoader", runtime)
        self.assertIn("pending.setReadOnly()", runtime)
        self.assertIn("ZipProbePolicy.validateEntries", runtime)
        self.assertIn("getSharedPreferences", runtime)
        for name in ("ZipProbeInstallActivity.kt", "ZipProbeRuntime.kt"):
            text = (ROOT / "native/android" / name).read_text(encoding="utf-8")
            self.assertNotIn("import android.content.pm.PackageInstaller", text)
            self.assertNotIn("packageManager.packageInstaller", text)
            self.assertNotIn("SessionParams(", text)
            self.assertNotIn("REQUEST_INSTALL_PACKAGES", text)

    def test_manifests_register_private_zip_activity(self):
        # patch_android_manifest is exercised against XML in BrowserManifestTests.
        for path in ("tools/stage_core_profile.py", "scripts/bootstrap.ps1"):
            source = (ROOT / path).read_text(encoding="utf-8")
            self.assertIn('android:name=".ZipProbeInstallActivity"', source)
            self.assertIn('android:exported="false"', source)
        self.assertIn('"openZipProbeInstaller" ->',
                      (ROOT / "native/android/MainActivity.kt").read_text(encoding="utf-8"))
        self.assertIn("'openZipProbeInstaller'",
                      (ROOT / "lib/src/modules/module_center_page.dart").read_text(encoding="utf-8"))

    def test_file_selection_reports_progress_and_terminal_status(self):
        activity = (ROOT / "native/android/ZipProbeInstallActivity.kt").read_text(encoding="utf-8")
        runtime = (ROOT / "native/android/ZipProbeRuntime.kt").read_text(encoding="utf-8")
        operation = (ROOT / "native/android/ZipProbeOperation.kt").read_text(encoding="utf-8")
        for expected in (
            "onActivityResult(requestCode: Int, resultCode: Int, data: Intent?)",
            "PICKER_NO_CONTENT_URI",
            "PICKER_NO_RESULT",
            "PICK_CANCELLED",
            "FILE_SELECTED",
            'work("INSTALL")',
            "progress.visibility = if (busy) View.VISIBLE else View.GONE",
            "ZipProbeOperation.observe",
            "ZipProbeOperation.removeObserver",
            "currentCoreVersionCode()",
            "setTextColor(Color.BLACK)",
        ):
            self.assertIn(expected, activity)
        self.assertIn('putString("result_code", value.code)', operation)
        self.assertIn('OPERATION_INTERRUPTED', operation)
        self.assertIn('Log.i(LOG_TAG', operation)
        self.assertIn('"getZipProbeState" ->',
                      (ROOT / "native/android/MainActivity.kt").read_text(encoding="utf-8"))
        self.assertIn('code == "INCOMPATIBLE_CORE"', runtime)
        self.assertIn('ZIP 要求最低 versionCode=', runtime)
        self.assertIn('当前 Core versionCode=', runtime)
        # ZIP workflow must not acquire installer privileges or bypass signer
        self.assertNotIn("packageManager.packageInstaller", activity)
        self.assertIn("verifySignedJar(context, target, moduleId)", runtime)

    @unittest.skipUnless(shutil.which("kotlinc") and shutil.which("java"),
                         "Kotlin compiler / Java runtime unavailable")
    def test_pure_kotlin_policy_rejects_unsigned_and_unsafe_archives(self):
        checks = """
import dev.omniflow.omniflow.*
fun main() {
  val good = ZipProbeManifest(1, "z1_probe", 2, 9, 1, "dev.omniflow.z1.ProbeEntry")
  check(ZipProbePolicy.validateManifest(good, 9) == null)
  check(ZipProbePolicy.validateManifest(good, 8) == "INCOMPATIBLE_CORE")
  check(ZipProbePolicy.validateManifest(good.copy(id="media"), 9) == "INCOMPATIBLE_CORE")
  check(ZipProbePolicy.validateManifest(good.copy(interfaceVersion=2), 9) == "INCOMPATIBLE_INTERFACE")
  check(ZipProbePolicy.validateManifest(good.copy(entryClass="evil.Runner"), 9) == "UNTRUSTED_ENTRY")
  val entries = listOf("module.json" to false, "classes.dex" to false,
    "META-INF/MANIFEST.MF" to false, "META-INF/TEST.SF" to false,
    "META-INF/TEST.RSA" to false)
  check(ZipProbePolicy.validateEntries(entries) == null)
  check(ZipProbePolicy.validateEntries(entries.dropLast(1)) == "UNSIGNED_ARCHIVE")
  check(ZipProbePolicy.validateEntries(entries + ("../classes.dex" to false)) == "UNSAFE_ARCHIVE_ENTRY")
  check(ZipProbePolicy.validateEntries(entries + ("MODULE.JSON" to false)) == "UNSAFE_ARCHIVE_ENTRY")
  check(ZipProbePolicy.validateEntries(entries + ("module.json" to false)) == "DUPLICATE_ARCHIVE_ENTRY")
  check(!ZipProbePolicy.allowedEntryName("libevil.so", false))
  println("ZIP_Z1_POLICY_OK")
}
"""
        with tempfile.TemporaryDirectory() as d:
            target = Path(d)
            source = target / "Checks.kt"
            source.write_text(checks, encoding="utf-8")
            jar = target / "checks.jar"
            built = subprocess.run(["kotlinc",
                str(ROOT / "native/android/ModuleHostContractV1.kt"),
                str(ROOT / "native/android/ZipProbePolicy.kt"), str(source),
                "-include-runtime", "-d", str(jar)],
                capture_output=True, text=True, timeout=120)
            self.assertEqual(built.returncode, 0, built.stdout + built.stderr)
            run = subprocess.run(["java", "-jar", str(jar)],
                                 capture_output=True, text=True, timeout=45)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn("ZIP_Z1_POLICY_OK", run.stdout)


if __name__ == "__main__":
    unittest.main()
