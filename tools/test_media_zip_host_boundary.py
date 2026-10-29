"""Media ZIP ABI foundation: source ownership, fail-closed install, and JVM stub checks.

These tests do NOT pretend that Android MediaSessionService, PlayerView
resources, APK/ZIP signatures or device startup have been validated.
"""
from __future__ import annotations

import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]


class MediaZipHostBoundaryTests(unittest.TestCase):
    def test_source_ownership_and_bootstrap(self):
        owners = json.loads((ROOT / "modules/source_owners.json").read_text(
            encoding="utf-8"))["sources"]
        self.assertEqual(owners["native/android/ZipMediaEntrypoint.kt"], "core")
        self.assertEqual(owners["native/android/MediaZipEntry.kt"], "media")
        core = (ROOT / "native/android/ZipMediaEntrypoint.kt").read_text(
            encoding="utf-8")
        self.assertNotIn("androidx.media3", core)
        self.assertNotIn("MediaPlayerActivity", core)
        self.assertIn("MediaCapabilityPort", core)
        media = (ROOT / "native/android/MediaZipEntry.kt").read_text(
            encoding="utf-8")
        for item in ("MediaCapabilityPortAdapter", "MediaPlayerActivity",
                     "MediaDownloadsActivity", "MediaShareActivity",
                     "MediaPlaybackService", "MediaDownloadService"):
            self.assertIn(item, media)
        for script in ("scripts/bootstrap.ps1", "scripts/bootstrap.sh"):
            body = (ROOT / script).read_text(encoding="utf-8")
            self.assertIn("ZipMediaEntrypoint.kt", body)
            self.assertIn("MediaZipEntry.kt", body)

    def test_runtime_requires_real_signed_media_zip_before_advertising(self):
        policy = (ROOT / "native/android/ZipProbePolicy.kt").read_text(
            encoding="utf-8")
        runtime = (ROOT / "native/android/ZipProbeRuntime.kt").read_text(
            encoding="utf-8")
        installer = (ROOT / "native/android/ZipProbeInstallActivity.kt").read_text(
            encoding="utf-8")
        profile = (ROOT / "native/android/ModuleBuildProfile.kt").read_text(
            encoding="utf-8")
        preferences = (ROOT / "native/android/ModulePreferences.kt").read_text(
            encoding="utf-8")
        self.assertIn('id == "media" -> "dev.omniflow.omniflow.MediaZipEntry"', policy)
        self.assertIn('ModuleHostContractV1.needsSpecialSystemHost(moduleId)', runtime)
        # A registered but disabled ZIP remains installed and can be enabled
        # again; component readiness gates availability, not package presence.
        self.assertNotIn('ModuleSystemComponentSwitch.isActive', profile)
        self.assertIn('ModuleBuildProfile.isInstalled(context, id)', preferences)
        self.assertIn('ModuleSystemComponentSwitch.isActive(context, id)', preferences)
        self.assertIn('ModuleHostContractV1.moduleIds + "z1_probe"', installer)
        self.assertNotIn('setOf("media") else emptySet()', profile)

    @unittest.skipUnless(shutil.which("kotlinc") and shutil.which("kotlin"),
                         "Kotlin CLI runtime unavailable")
    def test_typed_media_zip_abi_compiles_with_android_stubs(self):
        with tempfile.TemporaryDirectory() as folder:
            directory = Path(folder)
            android = directory / "Android.kt"
            android.write_text("package android.app\nopen class Activity\nopen class Service\n",
                               encoding="utf-8")
            context = directory / "Context.kt"
            context.write_text("package android.content\nopen class Context\n",
                               encoding="utf-8")
            messenger = directory / "Messenger.kt"
            messenger.write_text("package io.flutter.plugin.common\ninterface BinaryMessenger\n",
                                 encoding="utf-8")
            stubs = directory / "Stubs.kt"
            stubs.write_text("""
package dev.omniflow.omniflow
interface ZipProbeEntrypoint { fun selfTest(): String }
interface ZipSignedModuleEntrypointV1 : ZipProbeEntrypoint { val moduleId: String }
interface ZipSystemHostedModuleEntrypointV1 : ZipSignedModuleEntrypointV1 {
    fun hostReady(context: android.content.Context): Boolean
}
interface MediaCapabilityPort
interface WorkspaceFeatureBridge
interface ZipModuleProviderEntrypointV1 : ZipSignedModuleEntrypointV1 {
    fun createMediaCapabilityPort(): MediaCapabilityPort?
    fun createWorkspaceBridge(activity: android.app.Activity,
        messenger: io.flutter.plugin.common.BinaryMessenger): WorkspaceFeatureBridge?
}
class MediaWorkspaceBridge(activity: android.app.Activity,
    messenger: io.flutter.plugin.common.BinaryMessenger,
    autoRegister: Boolean) : WorkspaceFeatureBridge
class MediaCapabilityPortAdapter : MediaCapabilityPort
class MediaPlayerActivity : android.app.Activity()
class MediaDownloadsActivity : android.app.Activity()
class MediaShareActivity : android.app.Activity()
class MediaPlaybackService : android.app.Service()
class MediaDownloadService : android.app.Service()
""", encoding="utf-8")
            checks = directory / "Test.kt"
            checks.write_text("""
package dev.omniflow.omniflow
fun main() {
    val provider: ZipMediaEntrypoint = MediaZipEntry()
    check(provider.selfTest() == ZipMediaEntrypoint.SELF_TEST_REPLY)
    check(provider.moduleId == "media")
    check(!provider.hostReady(android.content.Context()))
    check(provider.createCapabilityPort() is MediaCapabilityPortAdapter)
    check((provider as ZipModuleProviderEntrypointV1).createMediaCapabilityPort() is MediaCapabilityPortAdapter)
    check(provider.createPlayerActivity() is MediaPlayerActivity)
    check(provider.createDownloadsActivity() is MediaDownloadsActivity)
    check(provider.createShareActivity() is MediaShareActivity)
    check(provider.createPlaybackService() is MediaPlaybackService)
    check(provider.createDownloadService() is MediaDownloadService)
}
""", encoding="utf-8")
            target = directory / "abi.jar"
            result = subprocess.run([
                shutil.which("kotlinc"),
                str(android), str(context), str(messenger), str(stubs), str(checks),
                str(ROOT / "native/android/ZipMediaEntrypoint.kt"),
                str(ROOT / "native/android/MediaZipEntry.kt"),
                "-d", str(target),
            ], capture_output=True, text=True, timeout=75)
            self.assertEqual(result.returncode, 0, result.stderr)
            run = subprocess.run([
                shutil.which("kotlin"), "-classpath", str(target),
                "dev.omniflow.omniflow.TestKt",
            ], capture_output=True, text=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stderr)


if __name__ == "__main__":
    unittest.main()
