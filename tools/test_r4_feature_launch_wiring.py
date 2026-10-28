"""Static R4 source guards; not Android compilation or Split APK install proof."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


class FeatureLaunchWiringGuard(unittest.TestCase):
    def test_core_uses_component_contract_not_optional_activity_class(self):
        contract = read("native/android/FeatureEntryPoints.kt")
        for kind in ("BROWSER_ACTIVITY", "MEDIA_PLAYER_ACTIVITY", "HOME_ACTIVITY",
                     "BROWSER_URL", "BROWSER_READER", "MEDIA_RESUME_SESSION", "HOME_PREVIEW"):
            self.assertIn("const val " + kind, contract)
        for path in ("native/android/MainActivity.kt",
                     "native/android/RouterEntryActivity.kt",
                     "native/android/OmniHomeActivity.kt"):
            code = read(path)
            self.assertIn("FeatureEntryPoints.", code)
            for forbidden in ("BrowserActivity::class.java", "MediaPlayerActivity::class.java"):
                self.assertNotIn(forbidden, code, path)
        main = read("native/android/MainActivity.kt")
        self.assertNotIn("OmniHomeActivity::class.java", main)
        self.assertIn("MODULE_NOT_INSTALLED", main)

    def test_contract_constants_match_feature_implementation(self):
        contract = read("native/android/FeatureEntryPoints.kt")
        for file, wire in [
            ("native/android/BrowserActivity.kt", "omniflow.browserUrl"),
            ("native/android/BrowserActivity.kt", "omniflow.browser.openReader"),
            ("native/android/MediaPlayerActivity.kt", "omniflow.media.resumeSession"),
            ("native/android/OmniHomeActivity.kt", "dev.omniflow.home.PREVIEW"),
        ]:
            self.assertIn(wire, contract)
            self.assertIn(wire, read(file))

    def test_browser_offers_third_party_player_without_media_reference(self):
        code = read("native/android/BrowserActivity.kt")
        self.assertIn("confirmExternalMediaPlayer(chosen)", code)
        self.assertIn("ExternalMediaLauncher.launch(this, request.url, candidate.kind)", code)
        launcher = read("native/android/ExternalMediaLauncher.kt")
        self.assertIn("Intent.ACTION_VIEW", launcher)
        self.assertIn("Intent.createChooser", launcher)
        self.assertNotRegex(launcher, r"\b(?:MediaPlayerActivity|MediaOfflineDownloads)\b")
        policy = read("native/android/ExternalMediaRoutePolicy.kt")
        for forbidden in ("rawUserInfo != null", "rawFragment != null"):
            self.assertIn(forbidden, policy)

    def test_bootstraps_ship_core_contracts_and_tests(self):
        for file in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            source = read(file)
            for expected in ("FeatureEntryPoints.kt", "FeatureEntryPointsTest.kt",
                             "ExternalMediaLauncher.kt", "ExternalMediaRoutePolicy.kt",
                             "ExternalMediaRouteChecks.kt", "ExternalMediaRoutePolicyTest.kt",
                             "module_boundary_guard.py"):
                self.assertIn(expected, source, file)


if __name__ == "__main__":
    unittest.main()
