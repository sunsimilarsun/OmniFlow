"""Lightweight regression guards runnable without Flutter/Android SDK."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8-sig")


class QualityPassGuards(unittest.TestCase):
    def test_router_cancels_superseded_local_provider_queries(self):
        router = read("native/android/RouterEntryActivity.kt")
        local = read("native/android/NativeLocalSearch.kt")
        self.assertIn("localSearchCancellation?.cancel()", router)
        self.assertIn("val scopes = searchUi.scopes", router)
        self.assertIn("NativeLocalSearch.search(applicationContext, text, cancellation, scopes)", router)
        self.assertIn("cancellation?.throwIfCanceled()", local)
        self.assertIn("launchRequested = null", router)
        self.assertIn("没有已启用的路由规则", router)
        self.assertIn("LAUNCHER_TTL_MS", local)
        self.assertRegex(local, r"cancellation\)\?\.use ")

    def test_saved_media_full_index_lookup_is_media_owned(self):
        browser = read("native/android/BrowserActivity.kt")
        index = read("native/android/MediaOfflineDownloads.kt")
        player = read("native/android/MediaPlayerActivity.kt")
        self.assertIn("MediaCapabilityRouter.invoke(applicationContext, request)", browser)
        self.assertIn("BrowserMediaHandoff.savedCandidatesRequest(", browser)
        self.assertIn('item["cacheEvidence"] == "complete"', browser)
        self.assertNotIn("MediaOfflineDownloads", browser)
        self.assertNotIn("querySavedMedia(", browser)
        self.assertIn("val reuse=MediaOfflineDownloads.reuseModeForState(task?.state)", player)
        self.assertIn("fun suggestCompletedByLocation(", index)
        self.assertIn("val cursor = index.getDownloads(Download.STATE_COMPLETED)", index)

    def test_fails_closed_on_storage_measurement_error(self):
        service = read("native/android/MediaDownloadService.kt")
        policy = read("native/android/MediaStoragePolicy.kt")
        self.assertIn("guardHandler.post(checkStorage)", service)
        self.assertIn("MediaStoragePolicy.STORAGE_CHECK_FAILED", service)
        self.assertIn("MediaStoragePolicy.STORAGE_CHECK_FAILED)", service)
        self.assertIn('STORAGE_CHECK_FAILED -> "无法核验存储空间，已保护性暂停"', policy)

    def test_card_editor_runtime_type_is_not_const_widget(self):
        page = read("lib/src/pages/info_cards_page.dart")
        self.assertNotIn("const Text(\n                      kind == InfoCardKind.feed", page)
        self.assertIn("Text(\n                      kind == InfoCardKind.feed", page)

    def test_http_card_connections_pin_validated_ip(self):
        service = read("lib/src/services/info_cards_repository.dart")
        self.assertIn("Socket.startConnect(pinnedAddress, connectUri.port)", service)
        self.assertIn("SecureSocket.secure(socket, host: connectUri.host", service)
        self.assertIn("ConnectionTask.fromSocket<Socket>(secure, tcp.cancel)", service)
        self.assertIn("supportedProtocols: const ['http/1.1']", service)
        self.assertRegex(service,
                         r"\.\.findProxy\s*=\s*\(_\)\s*\{\s*return 'DIRECT';\s*\}")
        self.assertIn("addresses.any(isUnsafeInfoCardAddress)", service)
        self.assertIn("request.followRedirects = false", service)
        self.assertIn("raw.length > 2048", service)
        self.assertIn("utf8.encode(encoded).length > 256 * 1024", service)


if __name__ == "__main__":
    unittest.main()
