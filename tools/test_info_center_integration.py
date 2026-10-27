#!/usr/bin/env python3
"""Lightweight source integration guards; not a replacement for APK tests."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[1]

def read(path):
    return (ROOT / path).read_text(encoding="utf-8-sig")

class InfoCenterIntegration(unittest.TestCase):
    def test_launcher_is_network_free_and_reads_local_snapshot_only(self):
        home = read("native/android/OmniHomeActivity.kt")
        store = read("native/android/HomeSnapshotStore.kt")
        self.assertIn("HomeSnapshotStore.read(applicationContext)", home)
        self.assertIn("omniflow_home_summary_v1", store)
        self.assertNotIn("HttpClient(", home)
        self.assertNotIn("FlutterEngine", home)
        self.assertNotIn("WebView(", home)
        self.assertNotIn("accessToken", store)
        self.assertNotIn("refreshToken", store)
        self.assertNotIn("val gmail:", store)
        self.assertNotIn("val outlook:", store)
        self.assertIn("retireLegacyMail", store)
    def test_api_cards_publish_bounded_local_home_projection(self):
        projection = read("lib/src/info_sources/home_info_snapshot.dart")
        page = read("lib/src/info_sources/info_sources_page.dart")
        router = read("lib/src/services/android_router.dart")
        host = read("native/android/MainActivity.kt")
        store = read("native/android/HomeSnapshotStore.kt")
        home = read("native/android/OmniHomeActivity.kt")
        self.assertIn("const int maxHomeInfoCards = 4", projection)
        self.assertIn("cardId", projection)
        self.assertIn("sourceId", projection)
        self.assertIn("updatedAt", projection)
        self.assertIn("await _publishHomeSnapshot()", page)
        self.assertIn("updateHomeInfoCards", router)
        self.assertIn('"updateHomeInfoCards"', host)
        self.assertIn("HomeInfoSnapshotPolicy.MAX_CARDS", store)
        self.assertIn("summary.infoCards.firstOrNull()", home)
        self.assertIn("refreshMinutes", projection)
        self.assertIn("isStaleAt(System.currentTimeMillis())", home)
        self.assertIn("sourceVersion == source.version", projection)
        self.assertIn("invalidateForVersion", page)
        self.assertIn("_homeWriteTail", page)
        tracker = read("lib/src/info_sources/source_refresh_controller.dart")
        self.assertIn("SourceRefreshBusyTracker", tracker)
        self.assertIn("_refreshing.begin(source)", page)
        self.assertIn("_refreshing.finish(source)", page)
        self.assertIn("jsonEncode(s.toJson()) == signature", tracker)
        self.assertNotIn("authRef", projection)
        self.assertNotIn("HttpClient(", store)
        self.assertNotIn("FlutterEngine", home)

    def test_feed_supports_folders_batch_and_reader(self):
        repo = read("lib/src/services/info_cards_repository.dart")
        page = read("lib/src/pages/info_cards_page.dart")
        reader = read("lib/src/services/feed_reader_repository.dart")
        browser = read("native/android/BrowserActivity.kt")
        self.assertIn("final String folder;", repo)
        self.assertIn("_filteredFeedItems", page)
        self.assertIn("_markAllVisibleRead", page)
        self.assertIn("openRssReader", page)
        self.assertIn("EXTRA_OPEN_READER", browser)
        self.assertIn("folder: selected[i].folder", page)
        self.assertIn("visit(body, '未分类', 0)", reader)
    def test_mail_retirement_has_no_business_or_network(self):
        cleanup = read("lib/src/services/legacy_mail_retirement.dart")
        self.assertFalse((ROOT / "lib/src/services/read_only_mail_service.dart").exists())
        self.assertIn("resetOnError: false", cleanup)
        self.assertIn("migrateOnAlgorithmChange: false", cleanup)
        self.assertNotIn("deleteAll(", cleanup)
        self.assertNotIn("HttpClient(", cleanup)
        self.assertNotIn("authorizeAndExchangeCode", cleanup)
    def test_retired_oauth_is_cleaned_by_both_bootstraps(self):
        for path in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            raw = read(path)
            self.assertNotIn("appAuthRedirectScheme", raw)
            self.assertNotIn("dev.omniflow.auth", raw)
            self.assertIn("retire_mail_host.py", raw)
            self.assertIn("HomeSnapshotStore.kt", raw)
    def test_flutter_workspace_does_not_start_from_router(self):
        main = read("lib/main.dart")
        self.assertIn("initialRetiredMail", main)
        self.assertIn("RetiredMailPage", main)
        self.assertNotIn("MailAccountsPage", main)
        self.assertIn("WorkspaceBridge(_workspaceChannel)", main)
        self.assertIn("initialRoute: '/'", main)
        self.assertIn("updateHomeRss", read("lib/src/services/android_router.dart"))
        self.assertIn("FEATURE_REMOVED", read("native/android/MainActivity.kt"))

if __name__ == "__main__":
    unittest.main()
