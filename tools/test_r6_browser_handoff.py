"""R6 Browser source-boundary regression checks.

These tests verify source wiring, not APK compilation, runtime permissions,
a PackageInstaller session, download completion or a third-party app receipt.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
BROWSER = ROOT / "native/android/BrowserActivity.kt"
CORE_ENTRY = ROOT / "native/android/FeatureEntryPoints.kt"
CORE_PORTS = ROOT / "native/android/OptionalFeaturePorts.kt"
MEDIA_PLAYER = ROOT / "native/android/MediaPlayerActivity.kt"


class BrowserR6BoundaryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.browser = BROWSER.read_text(encoding="utf-8")
        cls.core_entry = CORE_ENTRY.read_text(encoding="utf-8")
        cls.core_ports = CORE_PORTS.read_text(encoding="utf-8")
        cls.media_player = MEDIA_PLAYER.read_text(encoding="utf-8")

    def test_no_media_implementation_compile_dependencies(self):
        for symbol in (
            "androidx.media3", "MediaOfflineDownloads", "MediaPlaylistStore",
            "MediaPlayerActivity::class", "MediaDownloadsActivity::class",
            "MediaDownloadPresentation", "MediaDownloadService",
            "MediaDownloadsActivity", "MediaPlayerActivity",
        ):
            with self.subTest(symbol=symbol):
                self.assertNotIn(symbol, self.browser)
        self.assertIn("MediaSniffer", self.browser)

    def test_no_direct_notes_file_writer(self):
        self.assertNotIn("FreshNoteCapture", self.browser)
        self.assertNotIn("DocumentsWorkspace", self.browser)
        self.assertNotIn("DocumentsFailure", self.browser)
        self.assertIn("OptionalFeaturePorts.notes(applicationContext)", self.browser)
        self.assertIn("RouterNoteCapturePort", self.core_ports)
        self.assertIn("saveUserConfirmed(", self.core_ports)

    def test_media_is_optional_and_user_initiated(self):
        self.assertIn('ModulePreferences.isEnabled(this, "media")', self.browser)
        self.assertIn("MediaCapabilityRouter.invoke(applicationContext, request)", self.browser)
        invocation = self.browser.split('private fun invokeMedia(', 1)[1].split('private fun mediaFailure(', 1)[0]
        self.assertLess(invocation.index('validateRequest(request)'), invocation.index('MediaCapabilityRouter.invoke'))
        self.assertIn('if (invalid != null)', invocation)
        self.assertIn('return', invocation.split('if (invalid != null)', 1)[1].split('MediaCapabilityRouter.invoke', 1)[0])
        self.assertIn('const val MEDIA = "media"', self.core_entry)
        self.assertRegex(self.browser, r"private fun openMediaPlayer[\s\S]*?if \(!mediaReady\(\)\)")

    def test_browser_source_is_excluded_from_core_ownership(self):
        import json
        owners = json.loads((ROOT / "modules/source_owners.json").read_text(encoding="utf-8"))["sources"]
        self.assertEqual(owners["native/android/BrowserActivity.kt"], "browser")
        self.assertEqual(owners["native/android/MediaSniffer.kt"], "browser")
        self.assertEqual(owners["native/android/MediaPlayerActivity.kt"], "media")
        self.assertEqual(owners["native/android/content/FreshNoteCapture.kt"], "notes")

    def test_no_cross_module_startup(self):
        startup = self.browser.split("override fun onCreate(", 1)[1].split(
            "override fun onNewIntent(", 1)[0]
        self.assertNotIn("OptionalFeaturePorts.notes(", startup)
        self.assertNotIn("openMediaPlayer(", startup)
        self.assertNotIn("MediaOfflineDownloads", startup)

    def test_media_library_uses_core_entry_only(self):
        self.assertIn("invokeMedia(BrowserMediaHandoff.libraryRequest())", self.browser)
        self.assertIn('request(capability.LIBRARY, mapOf("action" to "open")', self.browser)
        self.assertIn('Media 已接收打开媒体库的请求', self.browser)
        self.assertIn('else -> mediaFailure(receipt)', self.browser)
        self.assertNotIn("MediaDownloadsActivity", self.browser)

    def test_typed_media_fields_are_mapped_by_media_owned_adapter(self):
        adapter = (ROOT / 'native/android/MediaCapabilityPortAdapter.kt').read_text(encoding='utf-8')
        protocol = (ROOT / 'native/android/MediaCapabilityProtocolV1.kt').read_text(encoding='utf-8')
        for key, extra, wire in (("url", "URL", "url"), ("kind", "KIND", "kind"),
                                ("title", "TITLE", "title"), ("refererOrigin", "REFERER", "safeReferer"),
                                ("userAgent", "USER_AGENT", "safeUserAgent")):
            with self.subTest(field=key):
                self.assertIn('"' + key + '"', self.browser)
                self.assertIn('"' + key + '"', protocol)
                self.assertIn('"' + key + '"', adapter)
                self.assertIn('putExtra(MediaPlayerActivity.EXTRA_' + extra, adapter)
                self.assertIn('"omniflow.media.' + wire + '"', self.media_player)
        self.assertNotIn('"omniflow.media.', self.browser)
        self.assertIn('MediaCapabilityProtocolV1.Outcome.UNKNOWN', self.browser)
        self.assertIn('不要自动重复操作', self.browser)

    def test_reuse_remains_media_owned(self):
        self.assertIn("MediaOfflineDownloads.reuseModeForState", self.media_player)
        self.assertIn("Download.STATE_COMPLETED", self.media_player)
        self.assertIn("MediaOfflineDownloads.enqueue(", self.media_player)
        self.assertNotIn("MediaOfflineDownloads.enqueue(", self.browser)
        self.assertIn('"confirmed" to true', self.browser)
        confirmation = self.browser.split('private fun confirmMediaSave(', 1)[1].split(
            'private fun startMediaDownload(', 1)[0]
        self.assertIn('.setNegativeButton("取消", null)', confirmation)
        self.assertIn('.setPositiveButton(if (verified)', confirmation)
        self.assertEqual(confirmation.count('startMediaDownload('), 1)
        self.assertLess(confirmation.index('.setPositiveButton('),
                        confirmation.index('startMediaDownload('))
        self.assertIn('"cacheEvidence"] == "complete"', self.browser)
        self.assertIn('不会自动下载', self.browser)

    def test_external_player_is_user_approved(self):
        self.assertIn("confirmExternalMediaPlayer", self.browser)
        self.assertIn("ExternalMediaRoutePolicy.prepare(", self.browser)
        self.assertIn("ExternalMediaLauncher.launch(", self.browser)
        self.assertIn("setPositiveButton(\"选择播放器\")", self.browser)

    def test_external_download_share_is_not_claimed_complete(self):
        self.assertIn("confirmExternalMediaDownloadShare", self.browser)
        self.assertIn("Intent.ACTION_SEND", self.browser)
        self.assertIn('putExtra(Intent.EXTRA_TEXT, request.url)', self.browser)
        self.assertIn("无法确认外部下载是否成功", self.browser)
        self.assertNotIn("下载已完成", self.browser)

    def test_notes_share_is_not_claimed_saved(self):
        self.assertIn("confirmExternalNoteShare", self.browser)
        self.assertIn("分享选择器打开不代表对方已接收", self.browser)
        self.assertIn("外部保存状态未知", self.browser)
        self.assertIn("MODULE_NOT_INSTALLED", self.browser)
        self.assertIn("MODULE_DISABLED", self.browser)

    def test_note_identity_preserved_after_uncertain_write(self):
        self.assertIn("captureAttempt", self.browser)
        self.assertIn("captureAttempt === attempt", self.browser)
        self.assertIn("previous.title == title && previous.url == url", self.browser)
        self.assertIn('webLink = body == null', self.browser)
        for code in ("WRITE_UNCERTAIN", "STATE_NOT_SAVED", "PRIMARY_PENDING_CONFLICT"):
            self.assertIn(code, self.browser)

    def test_stale_reader_and_selection_are_checked(self):
        self.assertIn("captureSelectedText()", self.browser)
        self.assertIn("window.getSelection()", self.browser)
        self.assertIn("captureRequestId", self.browser)
        self.assertIn("tab.navigationGeneration != generation", self.browser)
        self.assertIn("readerPanel === panel", self.browser)
        self.assertIn("readerTab.navigationGeneration == readerGeneration", self.browser)

    def test_browser_capabilities_still_present(self):
        for needle in (
            "BrowserHistoryStore", "BrowserBookmarkStore", "BrowserContentScripts",
            "BrowserUserScriptStore", "BrowserSubscriptionManager",
            "BrowserGestureSettings", "WebChromeClient", "onSaveInstanceState",
            "onResume()", "onPause()", "onDestroy()", "requestDownload(",
            "MediaSniffer.DOM_SCAN_JS", "confirmDeepProbe(",
        ):
            with self.subTest(capability=needle):
                self.assertIn(needle, self.browser)


if __name__ == "__main__":
    unittest.main()
