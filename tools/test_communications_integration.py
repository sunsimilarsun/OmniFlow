#!/usr/bin/env python3
"""SDK-independent integration contract for explicit email and RSS workspace entry."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

def source(path):
    return (ROOT / path).read_text(encoding="utf-8-sig")

class CommunicationsIntegrationTests(unittest.TestCase):
    def test_language_compile_guards(self):
        home = source("native/android/OmniHomeActivity.kt")
        rss_tests = source("test/info_cards_test.dart")
        self.assertEqual(home.count("companion object {"), 1)
        self.assertNotIn("'a' * 2100", rss_tests)

    def test_mail_delegation_never_reads_or_sends_account_content(self):
        mail = source("native/android/MailActions.kt")
        home = source("native/android/OmniHomeActivity.kt")
        main = source("native/android/MainActivity.kt")
        for required in ("Intent.makeMainSelectorActivity(", "Intent.CATEGORY_APP_EMAIL",
                         "Intent.ACTION_SENDTO", 'Uri.parse("mailto:")'):
            self.assertIn(required, mail)
        self.assertIn('button("邮件") { showMailOptions() }', home)
        self.assertIn("MailActions.inboxIntent()", home)
        self.assertIn("MailActions.composeIntent()", home)
        self.assertIn('"openEmailInbox", "composeEmail"', main)
        for forbidden in ("READ_SMS", "READ_CONTACTS", "READ_EMAIL",
                          "sendMessage(", "ContentResolver.query(", "IMAPStore"):
            self.assertNotIn(forbidden, mail)

    def test_rss_entry_is_lazy_flutter_workspace(self):
        home = source("native/android/OmniHomeActivity.kt")
        main = source("native/android/MainActivity.kt")
        flutter = source("lib/main.dart")
        settings = source("lib/src/pages/router_settings_page.dart")
        self.assertIn('button("RSS / 信息") { openInfoHub() }', home)
        self.assertIn('putExtra(MainActivity.EXTRA_DESTINATION, "info_hub")', home)
        self.assertIn('"getWorkspaceDestination"', main)
        self.assertIn('"openInfoHubFromNative"', main)
        self.assertIn("'getWorkspaceDestination'", flutter)
        self.assertIn("initialRoute: initialMail ? '/mail' : initialInfoHub ? '/info' : '/'", flutter)
        self.assertIn("'/info': (_) => const InfoCardsPage()", flutter)
        self.assertIn("RSS 订阅与信息卡片", settings)
        for forbidden in ("FlutterEngine", "WebView(", "MediaOfflineDownloads",
                          "fetchInfoCard(", "HttpClient("):
            self.assertNotIn(forbidden, home)

    def test_rss_safe_network_and_separate_prefs(self):
        repo = source("lib/src/services/info_cards_repository.dart")
        self.assertIn("extractFeedSnapshot", repo)
        self.assertIn("SecureSocket.secure(socket, host: connectUri.host", repo)
        self.assertIn("addresses.any(isUnsafeInfoCardAddress)", repo)
        self.assertIn("request.followRedirects = false", repo)
        self.assertIn("omniflow_info_cards_v1", repo)
        self.assertNotIn("omniflow_home_v1", repo)
        self.assertNotIn("omniflow.router.rules.v1", repo)

    def test_rss_read_state_and_opml_boundaries(self):
        repo = source("lib/src/services/feed_reader_repository.dart")
        page = source("lib/src/pages/info_cards_page.dart")
        tests = source("test/feed_reader_test.dart")
        self.assertIn("omniflow_rss_read_v1", repo)
        self.assertIn("maxPerFeed = 60", repo)
        self.assertIn("parseOpmlFeeds", repo)
        self.assertIn("exportOpmlFeeds", repo)
        self.assertIn("xmlUrl", repo)
        self.assertIn("DOCTYPE|ENTITY", repo)
        self.assertIn("_readWriteTail.then", page)
        self.assertIn("_importOpml()", page)
        self.assertIn("_exportOpml()", page)
        self.assertIn("只看未读", page)
        self.assertIn("标记已读", page)
        self.assertIn("SharedPreferences.setMockInitialValues", tests)
        self.assertNotIn("'a' *", tests)
        self.assertNotIn("'a' *", source("test/info_cards_test.dart"))

    def test_bootstraps_include_mail_helper(self):
        linux = source("scripts/bootstrap.sh")
        powershell = source("scripts/bootstrap.ps1")
        for script in (linux, powershell):
            self.assertIn("MailActions.kt", script)
            self.assertIn("OmniHomeActivity.kt", script)

if __name__ == "__main__":
    unittest.main()
