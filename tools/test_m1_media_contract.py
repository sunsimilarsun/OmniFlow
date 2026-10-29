"""M1 source guards for the public Core <-> Media ABI; no Android SDK required.

These guard compilation boundaries and protocol wiring, not runtime Media3
functionality, actual Split APK installation or cross-Gradle Kotlin compilation.
"""
from pathlib import Path
import json
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]


def read(relative: str) -> str:
    return (ROOT / relative).read_text(encoding="utf-8")


class MediaCapabilityContractM1Test(unittest.TestCase):
    def test_catalog_and_native_discovery_have_four_media_capabilities(self):
        ids = {"media.play", "media.download", "media.library",
               "media.saved_candidates"}
        catalog = json.loads(read("modules/catalog.json"))
        media = next(m for m in catalog["modules"] if m["id"] == "media")
        self.assertEqual(set(media["capabilities"]), ids)
        self.assertEqual(catalog["mediaCapabilityProtocolVersion"], 1)
        native = read("native/android/ModuleCatalog.kt")
        for capability in ids:
            self.assertIn('"' + capability + '"', native)
        discovery = read("native/android/ModuleCapabilityProtocolV1.kt")
        self.assertIn("object ModuleCapabilityProtocolV1", discovery)

    def test_core_contract_is_public_and_has_no_media3_dependency(self):
        src = read("native/android/MediaCapabilityProtocolV1.kt")
        self.assertIn("object MediaCapabilityProtocolV1", src)
        self.assertNotRegex(src, r"\binternal\s+object MediaCapabilityProtocolV1")
        self.assertIn("const val VERSION = 1", src)
        self.assertIn("fun parseRequest(raw: Any?)", src)
        self.assertIn("fun validateRequest(request: Request)", src)
        self.assertIn("fun fingerprint(request: Request)", src)
        self.assertIn("fun validReceiptData(capabilityId: String", src)
        self.assertIn("data class Request(", src)
        self.assertIn("data class Receipt(", src)
        for token in ("idempotencyKey", "requestId", "schemaVersion",
                      "USER_CONFIRMATION_REQUIRED", "IDEMPOTENCY_CONFLICT",
                      "MODULE_INCOMPATIBLE", "STATUS_UNKNOWN",
                      "ALREADY_COMPLETE", "INVALID_URL", "HOST_DETACHED"):
            self.assertIn(token, src)
        for forbidden in ("androidx.media3", "MediaSniffer", "MediaOfflineDownloads",
                          "BrowserActivity", "MethodChannel"):
            self.assertNotIn(forbidden, src)

    def test_core_has_a_public_native_facade_not_just_a_dto(self):
        router = read("native/android/MediaCapabilityRouter.kt")
        ports = read("native/android/OptionalFeaturePorts.kt")
        activity = read("native/android/MainActivity.kt")
        self.assertIn("object MediaCapabilityRouter", router)
        self.assertIn("fun invoke(", router)
        self.assertIn("AtomicBoolean(false)", router)
        self.assertIn("postDelayed(timeout, 30_000L)", router)
        self.assertIn("MediaCapabilityProtocolV1.validReceiptData", router)
        self.assertIn("MediaCapabilityProtocolV1.validateRequest", router)
        self.assertIn("OptionalFeaturePorts.media(context)", router)
        self.assertIn("Outcome.UNKNOWN", router)
        self.assertNotIn("MediaOfflineDownloads", router)
        self.assertNotIn("MediaPlayerActivity", router)
        self.assertIn("interface MediaCapabilityPort", ports)
        self.assertIn("fun media(context: Context): MediaCapabilityPort", ports)
        self.assertIn('"dev.omniflow.omniflow.MediaCapabilityPortAdapter"', ports)
        self.assertIn('"invokeMediaCapability" ->', activity)
        self.assertIn("MediaCapabilityRouter.invoke(applicationContext", activity)

    def test_cross_gradle_media_dependencies_use_public_abi(self):
        workspace = read("native/android/WorkspaceFeatureBridge.kt")
        host = read("native/android/WorkspaceFeatureHost.kt")
        bridge = read("native/android/MediaWorkspaceBridge.kt")
        ui = read("native/android/OmniNativeUi.kt")
        theme = read("native/android/SearchUiContract.kt")
        entry = read("native/android/FeatureEntryPoints.kt")
        self.assertIn("interface WorkspaceFeatureBridge {", workspace)
        self.assertNotIn("internal interface WorkspaceFeatureBridge", workspace)
        self.assertIn("genericActivityConstructor = true", workspace)
        self.assertIn("spec.genericActivityConstructor -> Activity::class.java", host)
        self.assertIn("private val activity: Activity,", bridge)
        self.assertNotIn("private val activity: MainActivity,", bridge)
        for symbol in ("data class OmniPalette", "object OmniNativeUi",
                       "class OmniGlyph"):
            self.assertIn(symbol, ui)
            self.assertNotIn("internal " + symbol, ui)
        self.assertIn("enum class OmniThemeMode", theme)
        self.assertNotIn("internal enum class OmniThemeMode", theme)
        self.assertIn("object FeatureEntryPoints", entry)
        self.assertNotIn("internal object FeatureEntryPoints", entry)
        tests = read("native/android/test/WorkspaceFeatureContractsTest.kt")
        self.assertIn("spec.genericActivityConstructor -> android.app.Activity::class.java", tests)

    def test_ownership_and_both_host_bootstraps_are_connected(self):
        ownership = json.loads(read("modules/source_owners.json"))["sources"]
        for path in ("native/android/MediaCapabilityProtocolV1.kt",
                     "native/android/MediaCapabilityRouter.kt"):
            self.assertEqual(ownership[path], "core")
        for script in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            body = read(script)
            for file in ("MediaCapabilityProtocolV1.kt",
                         "MediaCapabilityRouter.kt",
                         "MediaCapabilityProtocolChecks.kt",
                         "MediaCapabilityProtocolTest.kt"):
                self.assertIn(file, body)


if __name__ == "__main__":
    unittest.main()
