"""R6 Media-owned source and split-boundary regression tests (SDK independent).

These tests inspect *source contracts* only. They are not a substitute for
Kotlin/JUnit, Media3 instrumentation, Flutter, packaging or actual devices.
"""
from __future__ import annotations

import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native" / "android"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def media(name: str) -> str:
    return (NATIVE / name).read_text(encoding="utf-8")


class MediaR6IndependenceTest(unittest.TestCase):
    def test_media_owned_sources_no_browser_business_symbols(self):
        owners = json.loads(
            (ROOT / "modules/source_owners.json").read_text(encoding="utf-8")
        )["sources"]
        sources = [p for p, owner in owners.items()
                   if owner == "media" and p.endswith(".kt")]
        self.assertGreaterEqual(len(sources), 20)
        for path in sources:
            code = (ROOT / path).read_text(encoding="utf-8")
            with self.subTest(source=path):
                self.assertNotIn("MediaSniffer.", code)
                self.assertNotIn("MediaRequestContext.", code)
                self.assertNotIn("BrowserActivity::class.java", code)
                self.assertNotIn("FreshNoteCapture.", code)

    def test_session_is_owned_by_single_media_service(self):
        service = media("MediaPlaybackService.kt")
        owner = media("PlaybackSessionOwner.kt")
        bridge = media("MediaWorkspaceBridge.kt")
        self.assertIn("class MediaPlaybackService : MediaSessionService()", service)
        self.assertIn("PlaybackSessionOwner(applicationContext", service)
        self.assertIn("ExoPlayer.Builder(", owner)
        self.assertNotIn("ExoPlayer.Builder(", service)
        self.assertNotIn("DownloadManager(", service)
        self.assertIn("PlaybackSessionClient.connect(", bridge)
        self.assertIn("override fun close()", bridge)

    def test_duplicate_download_guard_precedes_dispatch(self):
        source = media("MediaOfflineDownloads.kt")
        start = source.index("fun enqueue(context: Context, url: String")
        end = source.index("fun retry(context: Context", start)
        block = source[start:end]
        self.assertLess(block.index("when (reuseMode(context, url))"),
                        block.index("DownloadService.sendAddDownload("))
        self.assertEqual(block.count("DownloadService.sendAddDownload("), 1)
        for token in (
            "ReuseMode.COMPLETED -> {",
            "completedCacheEvidence(context, completed)",
            "MediaCompletedCachePolicy.Evidence.MISSING",
            "ReuseMode.IN_PROGRESS -> return AddResult.ALREADY_DOWNLOADING",
            "ReuseMode.PAUSED -> return AddResult.PAUSED",
            "ReuseMode.FAILED -> return AddResult.FAILED",
            "ReuseMode.BUSY -> return AddResult.BUSY",
            "pendingSaves.admit(",
        ):
            self.assertIn(token, block)

    def test_completed_record_does_not_imply_complete_offline_cache(self):
        store = media("MediaOfflineDownloads.kt")
        guard = media("MediaSavedCandidateMatch.kt")
        for token in ("ContentMetadata.getContentLength(",
                      "completed.contentLength", "source.isCached(url, 0L, length)",
                      "Evidence.MISSING", "Evidence.UNKNOWN"):
            self.assertIn(token, store)
        self.assertIn("internal object MediaCompletedCachePolicy", guard)
        self.assertIn("if (!direct || expectedBytes < 0L) return Evidence.UNKNOWN", guard)
        self.assertIn("if (expectedBytes == 0L) return Evidence.MISSING", guard)
        self.assertIn("return if (fullyCached) Evidence.VERIFIED else Evidence.MISSING", guard)
        self.assertIn("cacheSource.setUpstreamDataSourceFactory(null)", store)

    def test_standalone_playback_no_browser_dependency(self):
        player = media("MediaPlayerActivity.kt")
        library = media("MediaDownloadsActivity.kt")
        playlist = media("MediaPlaylistStore.kt")
        self.assertIn("class MediaShareActivity : Activity()", player)
        self.assertIn("incoming?.getCharSequenceExtra(Intent.EXTRA_TEXT)", player)
        self.assertIn("MediaSourcePolicy.safeHttpUrl(urlField.text.toString().trim())", library)
        self.assertIn("播放链接（不自动下载）", library)
        self.assertIn("MediaDownloadsActivity::class.java", player)
        self.assertIn("fun publishItems(context: Context, selected: Item,", playlist)
        self.assertIn("fun publish(context: Context, selected: Any, candidates: List<*>", playlist)
        self.assertNotIn("MediaSniffer.", playlist)
        share = player[player.index("class MediaShareActivity : Activity()"):]
        self.assertNotIn("MediaOfflineDownloads.enqueue(", share)
        self.assertNotIn("EXTRA_USE_OFFLINE", share)
        self.assertNotIn("EXTRA_REFERER", share)

    def test_media_manifest_is_unwired_candidate_with_private_services(self):
        path = ROOT / "modules/media/android/src/main/AndroidManifest.xml"
        xml = ET.fromstring(path.read_text(encoding="utf-8"))
        app = xml.find("application")
        self.assertIsNotNone(app)
        activities = {
            x.get(ANDROID_NS + "name"): x for x in app.findall("activity")
        }
        share = activities[".MediaShareActivity"]
        self.assertEqual(share.get(ANDROID_NS + "exported"), "true")
        self.assertEqual(activities[".MediaPlayerActivity"].get(
            ANDROID_NS + "exported"), "false")
        self.assertEqual(activities[".MediaDownloadsActivity"].get(
            ANDROID_NS + "exported"), "false")
        shared_actions = {
            action.get(ANDROID_NS + "name")
            for f in share.findall("intent-filter")
            for action in f.findall("action")
        }
        self.assertIn("android.intent.action.SEND", shared_actions)
        self.assertIn("android.intent.action.VIEW", shared_actions)
        services = {x.get(ANDROID_NS + "name"): x
                    for x in app.findall("service")}
        for name in (".MediaDownloadService", ".MediaPlaybackService"):
            self.assertEqual(services[name].get(ANDROID_NS + "exported"), "false")
        self.assertEqual(services[".MediaPlaybackService"].get(
            ANDROID_NS + "foregroundServiceType"), "mediaPlayback")
        self.assertEqual(services[".MediaDownloadService"].get(
            ANDROID_NS + "foregroundServiceType"), "dataSync")

    def test_source_checks_have_junit_counterparts(self):
        test = (NATIVE / "test/MediaSavedCandidateMatchTest.kt").read_text(
            encoding="utf-8")
        for token in ("mediaUrlValidationIsIndependentOfDiscovery",
                      "onlyValidatedRequestHeadersCrossTheMediaBoundary",
                      "completedIndexNeedsVerifiedDirectCacheEvidence",
                      "MediaCompletedCachePolicy.classify"):
            self.assertIn(token, test)


if __name__ == "__main__":
    unittest.main()
