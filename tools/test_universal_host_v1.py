"""Core universal ZIP host v12: pure JVM ABI and generated manifest tests.

This module does not substitute for Android Gradle or ART device acceptance.
"""
from __future__ import annotations

import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
A = "{http://schemas.android.com/apk/res/android}"


class UniversalHostTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("kotlinc") and shutil.which("java"),
                         "Kotlin compiler or JDK runtime unavailable")
    def test_host_policy_compiles_and_rejects_invalid_routes(self):
        source = """
import dev.omniflow.omniflow.*
fun main() {
    check(ModuleHostContractV1.moduleIds.size == 8)
    check(ModuleHostContractV1.genericIds.size == 5)
    check(ModuleHostContractV1.acceptsScreen("notes", "editor"))
    check(!ModuleHostContractV1.acceptsScreen("media", "editor"))
    check(!ModuleHostContractV1.acceptsScreen("../bad", "list"))
    check(ModuleHostContractV1.acceptsJob("rss", "refresh"))
    check(!ModuleHostContractV1.acceptsJob("rss", "root"))
    check(ModuleHostContractV1.acceptsOpaqueToken("abc_19"))
    check(!ModuleHostContractV1.acceptsOpaqueToken("../file"))
    check(ModuleHostContractV1.systemOwner(
        "dev.omniflow.omniflow.MediaPlaybackService") == "media")
    check(ModuleHostContractV1.systemOwner("evil.Service") == null)
    check(ModuleHostContractV1.systemOwner(
        "dev.omniflow.omniflow.TodoAlarmReceiver") == "todo")
    check(ModuleHostContractV1.needsSpecialSystemHost("todo"))
    for (id in ModuleHostContractV1.genericIds) {
        val signed = ZipProbeManifest(1, id, 1, 12, 1,
            ModuleHostContractV1.ENTRY_CLASS)
        check(ZipProbePolicy.validateManifest(signed, 12) == null)
        check(ZipProbePolicy.validateManifest(signed, 10) ==
            "INCOMPATIBLE_CORE")
        check(ZipProbePolicy.validateManifest(
            signed.copy(entryClass = "evil.Entry"), 12) == "UNTRUSTED_ENTRY")
    }
    val media = ZipProbeManifest(1, "media", 1, 12, 1,
        "dev.omniflow.omniflow.MediaZipEntry")
    check(ZipProbePolicy.validateManifest(media, 12) == null)
    check(ZipProbePolicy.validateManifest(media.copy(id="unknown"), 12) ==
        "UNSUPPORTED_MODULE")
    check(ZipProbePolicy.allowedEntryName("assets/help.json", false))
    check(!ZipProbePolicy.allowedEntryName("assets/run.sh", false))
    check(!ZipProbePolicy.allowedEntryName("assets/../foo.png", false))
    println("UNIVERSAL_HOST_POLICY_OK")
}
"""
        with tempfile.TemporaryDirectory() as temp:
            code = Path(temp) / "Check.kt"
            code.write_text(source, encoding="utf-8")
            compiled = Path(temp) / "policy.jar"
            result = subprocess.run([
                shutil.which("kotlinc"),
                str(ROOT / "native/android/ModuleHostContractV1.kt"),
                str(ROOT / "native/android/ZipProbePolicy.kt"),
                str(code), "-include-runtime", "-d", str(compiled),
            ], capture_output=True, text=True, timeout=120)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            run = subprocess.run(["java", "-jar", str(compiled)],
                                 capture_output=True, text=True, timeout=45)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn("UNIVERSAL_HOST_POLICY_OK", run.stdout)

    def test_core_sources_are_owned_and_copied(self):
        owners = json.loads((ROOT / "modules/source_owners.json").read_text(
            encoding="utf-8"))["sources"]
        names = ("ModuleHostContractV1", "HostedModuleScreen",
                 "ModuleHostActivity", "ModuleHostService",
                 "ModuleSystemComponentSwitch", "OmniHostApplication",
                 "OmniHostComponentFactory")
        for name in names:
            self.assertEqual(owners["native/android/" + name + ".kt"], "core")
            for script in ("scripts/bootstrap.ps1", "scripts/bootstrap.sh"):
                self.assertIn(name + ".kt",
                              (ROOT / script).read_text(encoding="utf-8"))

    def test_core_manifest_has_disabled_system_components(self):
        from stage_core_profile import patch_manifest
        template = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application android:name="STAGED_APPLICATION">
    <activity android:name=".MainActivity" android:exported="true"
      android:theme="@style/LaunchTheme" android:taskAffinity="">
      <meta-data android:name="io.flutter.embedding.android.NormalTheme"
        android:resource="@style/NormalTheme"/>
      <intent-filter><action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>"""
        template = template.replace("STAGED_APPLICATION", chr(36) + "{applicationName}")
        with tempfile.TemporaryDirectory() as temp:
            manifest = Path(temp) / "AndroidManifest.xml"
            manifest.write_text(template, encoding="utf-8")
            patch_manifest(manifest)
            result = manifest.read_text(encoding="utf-8")
        root = ET.fromstring(result)
        app = root.find("application")
        self.assertEqual(app.get(A + "name"), ".OmniHostApplication")
        self.assertEqual(app.get(A + "appComponentFactory"),
                         ".OmniHostComponentFactory")
        components = {
            c.get(A + "name"): c for c in app
            if c.tag in ("activity", "service", "receiver")
        }
        for name in (".ModuleHostActivity", ".ModuleHostService"):
            self.assertEqual(components[name].get(A + "exported"), "false")
        for name in (".MediaPlayerActivity", ".MediaDownloadsActivity",
                     ".MediaShareActivity", ".MediaPlaybackService",
                     ".MediaDownloadService", ".PlayerPipActionReceiver",
                     ".OmniHomeActivity", ".TodoAlarmReceiver"):
            self.assertEqual(components[name].get(A + "enabled"), "false")
        self.assertEqual(components[".OmniHomeActivity"].get(A + "exported"), "true")
        self.assertNotIn("REQUEST_INSTALL_PACKAGES", result)

    def test_special_media_host_is_fail_closed_until_real_resources(self):
        implementation = (ROOT / "native/android/MediaZipEntry.kt").read_text(
            encoding="utf-8")
        loader = (ROOT / "native/android/ZipProbeRuntime.kt").read_text(
            encoding="utf-8")
        switch = (ROOT / "native/android/ModuleSystemComponentSwitch.kt").read_text(
            encoding="utf-8")
        self.assertIn("MediaZipHostReadiness.check(context, javaClass.classLoader)", implementation)
        self.assertIn('moduleLoader.loadClass("dev.omniflow.omniflow.MediaResourceContract")', implementation)
        self.assertIn('.invoke(null, context, moduleLoader) != true) return false', implementation)
        self.assertIn('compiledId != hostId) return false', implementation)
        self.assertIn('type.classLoader !== moduleLoader) return false', implementation)
        self.assertIn('throw Rejected("HOST_NOT_READY")', loader)
        self.assertIn("loadSystemComponents(context.applicationContext, moduleId)", switch)
        self.assertIn("ModulePreferences.isRequestedEnabled(context, moduleId)", switch)
        self.assertIn("!acceptsType(name, type)", switch)

    def test_release_r8_retains_public_zip_abi(self):
        rules = (ROOT / "modules/proguard/omniflow_zip_host_v1.pro").read_text(
            encoding="utf-8")
        stage = (ROOT / "tools/stage_core_profile.py").read_text(
            encoding="utf-8")
        self.assertIn('proguardFiles("omniflow_zip_host_v1.pro")', stage)
        for symbol in ("ZipSignedModuleEntrypointV1",
                       "ZipSystemHostedModuleEntrypointV1",
                       "ZipHostedModuleEntrypointV1",
                       "ZipMediaEntrypoint", "HostedBrowserScreen"):
            self.assertIn("dev.omniflow.omniflow." + symbol, rules)

    def test_system_factory_requires_signed_runtime(self):
        runtime = (ROOT / "native/android/ZipProbeRuntime.kt").read_text(
            encoding="utf-8")
        factory = (ROOT / "native/android/OmniHostComponentFactory.kt").read_text(
            encoding="utf-8")
        switch = (ROOT / "native/android/ModuleSystemComponentSwitch.kt").read_text(
            encoding="utf-8")
        self.assertIn("registeredEntry(context, owner).second", runtime)
        self.assertIn("checkFileAndProbe(context, name, moduleId)", runtime)
        self.assertIn("ZipProbeRuntime.loadSystemComponent(app, name)", factory)
        self.assertIn("ModulePreferences.isEnabled(app, owner)", factory)
        self.assertIn("activateVerified(context, moduleId)", runtime)
        self.assertIn("ZipProbeRuntime.loadSystemComponents(context.applicationContext, moduleId)", switch)
        self.assertIn("UnavailableReceiver()", factory)
        self.assertNotIn("DexClassLoader", factory)
        self.assertNotIn("Class.forName", factory)


if __name__ == "__main__":
    unittest.main()
