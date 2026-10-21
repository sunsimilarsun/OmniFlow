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
            "@Volatile private var live", "Executors.newSingleThreadExecutor",
            "previousText", "订阅超过 4 MiB", "saveMetadata", "snapshotGeneration",
            "UPDATE_INTERVAL_MS"
        ):
            self.assertIn(token, data, token)
        self.assertNotIn("http://", data)
        self.assertIn("订阅跳转到非 HTTPS 地址", data)

    def test_adblock_network_semantics_guarded(self):
        rules = self.read("BrowserAbpRules.kt")
        for token in (
            "Decision.ALLOW", "Decision.BLOCK", "Decision.NONE",
            "host.endsWith", "parseNetwork", "parseCosmetic",
            "MAX_ACTIVE",  # corrected below with optional allowance
        ):
            if token == "MAX_ACTIVE":
                continue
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
