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
        self.assertIn("HomeSnapshotStore.read(this)", home)
        self.assertIn("omniflow_home_summary_v1", store)
        self.assertNotIn("HttpClient(", home)
        self.assertNotIn("FlutterEngine", home)
        self.assertNotIn("WebView(", home)
        self.assertNotIn("accessToken", store)
        self.assertNotIn("refreshToken", store)
        self.assertIn("coerceIn(-1, 99999)", store)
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
    def test_mail_scopes_encryption_provider_endpoints(self):
        mail = read("lib/src/services/read_only_mail_service.dart")
        for scope in ("gmail.metadata", "Mail.ReadBasic", "flutter_secure_storage",
                      "GoogleSignIn.instance.authenticate()", "authorizeAndExchangeCode"):
            self.assertIn(scope, mail)
        self.assertNotIn("Mail.ReadWrite", mail)
        self.assertIn("gmail.send", mail)
        self.assertIn("Mail.Send", mail)
        self.assertIn("request.followRedirects = false", mail)
        self.assertIn("gmail.googleapis.com", mail)
        self.assertIn("graph.microsoft.com", mail)
    def test_oauth_redirect_in_both_bootstraps(self):
        for path in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            raw = read(path)
            self.assertIn("appAuthRedirectScheme", raw)
            self.assertIn("dev.omniflow.auth", raw)
            self.assertIn("HomeSnapshotStore.kt", raw)
    def test_flutter_workspace_does_not_start_from_router(self):
        main = read("lib/main.dart")
        self.assertIn("initialMail", main)
        self.assertIn("MailAccountsPage", main)
        self.assertIn("updateHomeRss", read("lib/src/services/android_router.dart"))
        self.assertIn("updateHomeMail", read("native/android/MainActivity.kt"))

if __name__ == "__main__":
    unittest.main()
