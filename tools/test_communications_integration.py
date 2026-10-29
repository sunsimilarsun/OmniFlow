#!/usr/bin/env python3
"""SDK-independent RSS contract without a retired mail business layer."""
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

    def test_retired_mail_has_no_launcher_or_external_delegate(self):
        home = source("native/android/OmniHomeActivity.kt")
        main = source("native/android/MainActivity.kt")
        settings = source("lib/src/pages/router_settings_page.dart")
        self.assertNotIn("openMailHub", home)
        self.assertNotIn('button("邮件")', home)
        self.assertNotIn("MailAccountsPage", settings)
        self.assertFalse((ROOT / "lib/src/pages/retired_mail_page.dart").exists())
        self.assertNotIn('retireLegacyMailSnapshot', main)
        self.assertNotIn("MailActions.", home)
        self.assertNotIn("MailActions.", main)
        self.assertNotIn("composeEmail(", source("lib/src/services/android_router.dart"))
        self.assertNotIn('"openEmailInbox", "composeEmail"', main)
        self.assertNotIn("打开邮件客户端", settings)
        self.assertNotIn("撰写邮件", settings)
        self.assertFalse((ROOT / "native/android/MailActions.kt").exists())
        self.assertFalse((ROOT / "lib/src/pages/mail_accounts_page.dart").exists())

    def test_rss_entry_is_lazy_flutter_workspace(self):
        home = source("native/android/OmniHomeActivity.kt")
        main = source("native/android/MainActivity.kt")
        flutter = source("lib/main.dart")
        settings = source("lib/src/pages/router_settings_page.dart")
        self.assertIn("onClick = ::openInfoHub", home)
        self.assertIn("RSS 订阅本地快照，打开信息中心", home)
        self.assertIn('putExtra(MainActivity.EXTRA_DESTINATION, "info_hub")', home)
        self.assertIn('"getWorkspaceLaunch"', main)
        self.assertIn('"ackWorkspaceLaunch"', main)
        self.assertIn('"workspaceLaunchUpdated"', main)
        self.assertNotIn("getWorkspaceDestination", main)
        self.assertNotIn("initialRoute: initialMail ? '/mail'", flutter)
        self.assertIn("initialInfoHub", flutter)
        self.assertIn("home: FullWorkspacePages.destination(", flutter)
        self.assertIn("'/settings': (_) => FullWorkspacePages.destination(", flutter)
        self.assertIn("navigator.pushNamedAndRemoveUntil<void>(destination.route", flutter)
        self.assertIn("WorkspaceDestination.settings", flutter)
        self.assertIn("'/info': (_) => FullWorkspacePages.destination(", flutter)
        self.assertIn("InfoCardsPage(onCreateNote: _createNote)",
                      source("lib/src/workspace/full_workspace_pages.dart"))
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

    def test_bootstraps_exclude_legacy_mail_delegate(self):
        linux = source("scripts/bootstrap.sh")
        powershell = source("scripts/bootstrap.ps1")
        for script in (linux, powershell):
            self.assertNotIn("retire_mail_host.py", script)
            self.assertNotIn('cp "$root/native/android/MailActions.kt"', script)
            self.assertNotIn("Copy-Item (Join-Path $project 'native/android/MailActions.kt')", script)
            self.assertIn("OmniHomeActivity.kt", script)

if __name__ == "__main__":
    unittest.main()
