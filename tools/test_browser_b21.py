#!/usr/bin/env python3
"""B2.1 structural guard; the actual ABP semantics are exercised by Kotlin/JUnit."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "native/android"


class BrowserSubscriptionsTests(unittest.TestCase):
    def read(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_router_and_host_remain_lazy(self):
        router = self.read("RouterEntryActivity.kt")
        host = self.read("MainActivity.kt")
        for token in ("BrowserSubscriptionManager", "BrowserAbpRules",
                      "BrowserSubscriptionsActivity", "BrowserContentScripts"):
            self.assertNotIn(token, router)
            self.assertNotIn(token, host)
        self.assertNotIn("WebView(", router)

    def test_bounded_https_sources_and_rollback(self):
        data = self.read("BrowserSubscriptionManager.kt")
        for token in (
            "MAX_SUBSCRIPTIONS", "MAX_REDIRECTS", "connectTimeout",
            "readTimeout", "MAX_BYTES", 'scheme.equals("https"',
            "AtomicFile(", "CodingErrorAction.REPORT",
            "@Volatile private var live", "ThreadPoolExecutor(",
            "previousText", "订阅超过 32 MiB", "saveMetadata", "snapshotGeneration",
            "UPDATE_INTERVAL_MS"
        ):
            self.assertIn(token, data, token)
        self.assertNotIn("http://", data)
        self.assertIn("订阅跳转到非 HTTPS 地址", data)
        # Keep one serialized worker, now allowing the idle thread to retire.
        self.assertRegex(data, r"ThreadPoolExecutor\(\s*1,\s*1,")
        self.assertIn("allowCoreThreadTimeOut(true)", data)

    def test_expanded_subscription_budgets_and_index(self):
        rules = self.read("BrowserAbpRules.kt")
        manager = self.read("BrowserSubscriptionManager.kt")
        gui = self.read("BrowserSubscriptionsActivity.kt")
        self.assertIn("const val MAX_BYTES = 32 * 1024 * 1024", rules)
        self.assertIn("const val MAX_LINES = 600_000", rules)
        self.assertIn("const val MAX_RULES = 200_000", rules)
        self.assertIn("const val MAX_COSMETIC = 50_000", rules)
        self.assertIn("private val domainCosmetics:", rules)
        self.assertIn("fun supportedCosmeticCount()", rules)
        self.assertIn("MAX_ACTIVE_NETWORK_RULES = 400_000", manager)
        self.assertIn("MAX_ACTIVE_COSMETIC_RULES = 100_000", manager)
        self.assertIn("32 MiB", gui)
        self.assertIn("20 万网络规则", gui)
        self.assertNotIn("MAX_ACTIVE_NETWORK_RULES = 60_000", manager)

    def test_adblock_network_semantics_guarded(self):
        rules = self.read("BrowserAbpRules.kt")
        for token in (
            "Decision.ALLOW", "Decision.BLOCK", "Decision.NONE",
            "site.endsWith", "parseNetwork", "parseCosmetic",
        ):
            self.assertIn(token, rules, token)
        self.assertIn("if (!line.startsWith", rules)
        self.assertIn('else -> return null', rules)
        self.assertIn("private fun safeCssSelector", rules)
        self.assertIn("MAX_LINES", rules)
        self.assertIn("MAX_RULES", rules)
        self.assertIn("MAX_COSMETIC", rules)
        self.assertIn("cosmeticExceptions", rules)

    def test_browser_interception_and_ui_consent(self):
        browser = self.read("BrowserActivity.kt")
        gui = self.read("BrowserSubscriptionsActivity.kt")
        self.assertIn("subscriptions.decide(", browser)
        self.assertIn("BrowserAbpRules.Decision.ALLOW -> false", browser)
        self.assertIn("BrowserAbpRules.Decision.BLOCK -> true", browser)
        self.assertIn("JSONObject.quote(css)", browser)
        self.assertIn("管理 Adblock 订阅", browser)
        for token in ("ACTION_OPEN_DOCUMENT", "addHttpsSubscription",
                      "importLocalText", "updateOne(", "updateAll",
                      "setEnabled(", "setPositiveButton(\"确认删除\")"):
            self.assertIn(token, gui)
        self.assertNotIn("addJavascriptInterface", browser)
        self.assertTrue((SRC / "test/BrowserAbpRulesTest.kt").exists())

    def test_kotlin_fixtures_use_single_escape_for_abp_dollar(self):
        fixtures = self.read("test/BrowserAbpRulesTest.kt")
        # A doubled backslash inside a normal Kotlin string escapes the slash,
        # leaving the dollar to interpolate an accidental variable name.
        self.assertNotIn(chr(92) * 2 + "$", fixtures)

    def test_official_presets_are_explicit_opt_in(self):
        gui = self.read("BrowserSubscriptionsActivity.kt")
        self.assertIn("showRecommendedLists()", gui)
        self.assertIn("https://easylist.to/easylist/easylist.txt", gui)
        self.assertIn(
            "https://filters.adtidy.org/extension/chromium/filters/224.txt", gui
        )
        self.assertIn('setPositiveButton("下载并添加")', gui)
        self.assertIn('setNegativeButton("取消"', gui)
        self.assertIn("manager.addHttpsSubscription(address", gui)
        rules = self.read("BrowserAbpRules.kt")
        self.assertIn("commonMultiPartSuffixes", rules)
        self.assertIn('"co.uk"', rules)
        self.assertIn('"com.cn"', rules)

    def test_generated_native_sources_registered(self):
        shell = (ROOT / "scripts/bootstrap.sh").read_text(encoding="utf-8")
        windows = (ROOT / "scripts/bootstrap.ps1").read_text(encoding="utf-8")
        manifest = (ROOT / "scripts/patch_android_manifest.py").read_text(encoding="utf-8")
        for name in ("BrowserAbpRules.kt", "BrowserSubscriptionManager.kt",
                     "BrowserSubscriptionsActivity.kt", "BrowserAbpRulesTest.kt"):
            self.assertIn(name, shell)
            self.assertIn(name, windows)
        self.assertIn('android:exported="false"', manifest)
        self.assertIn(".BrowserSubscriptionsActivity", manifest)


if __name__ == "__main__":
    unittest.main()
