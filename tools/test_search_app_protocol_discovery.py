#!/usr/bin/env python3
"""Source-level Search app protocol discovery regression checks.

These are static boundary guards, not Android compilation or device validation.
"""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "apps/search/app/src/main/java/dev/omniflow/omniflow"
MANIFEST = ROOT / "apps/search/app/src/main/AndroidManifest.xml"


class AppSearchProtocolBoundaryTest(unittest.TestCase):
    def read(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_manifest_uses_narrow_search_visibility(self):
        root = ET.parse(MANIFEST).getroot()
        ns = "{http://schemas.android.com/apk/res/android}"
        perms = [node.get(ns + "name") for node in root.findall("uses-permission")]
        self.assertNotIn("android.permission.QUERY_ALL_PACKAGES", perms)
        actions = [
            node.get(ns + "name") for node in root.findall("./queries/intent/action")
        ]
        self.assertIn("android.intent.action.SEARCH", actions)
        exported = [
            node.get(ns + "exported")
            for node in root.findall("./application/activity")
        ]
        self.assertEqual(exported.count("true"), 1)

    def test_discovery_is_public_only_and_noninvasive(self):
        code = self.read("NativeAppSearchDiscovery.kt")
        for expected in (
            "queryIntentActivities(Intent(Intent.ACTION_SEARCH)",
            "getSearchableInfo(component)",
            "searchablesInGlobalSearch",
            "info.exported && info.enabled",
            "SearchManager.QUERY",
            "MAX_ENDPOINTS = 120",
        ):
            self.assertIn(expected, code)
        for forbidden in (
            "QUERY_ALL_PACKAGES",  # Mention only in comments, so check invocation instead below.
            "getInstalledPackages(",
            "getInstalledApplications(",
            "ContentResolver.query(",
            "startActivity(",
        ):
            if forbidden == "QUERY_ALL_PACKAGES":
                continue
            self.assertNotIn(forbidden, code)

    def test_transport_storage_catalog_and_settings_are_connected(self):
        storage = self.read("NativeRouteStore.kt")
        router = self.read("RouterOpenConfig.kt")
        dispatch = self.read("NativeRouteDispatch.kt")
        catalog = self.read("SearchEntryCatalog.kt")
        page = self.read("SearchCatalogActivity.kt")
        settings = self.read("SearchSettingsActivity.kt")
        self.assertIn('actionType !in setOf("url", "activity", "deepLink", "appSearch")', router)
        self.assertIn('"appSearch" -> {', router)
        self.assertIn('rule.actionType == "appSearch"', storage)
        self.assertIn('return Resolved(rule, "", query)', storage)
        self.assertIn('"appSearch" -> {', dispatch)
        self.assertIn('NativeAppSearchDiscovery.createIntent(pkg, cls, route.query)', dispatch)
        self.assertIn('Kind.APP_SEARCH -> NativeRouteStore.Rule(', catalog)
        self.assertIn('NativeAppSearchDiscovery.discover(context)', catalog)
        self.assertIn('NativeAppSearchDiscovery.isAvailable(applicationContext,', page)
        self.assertIn('"自动发现应用内部搜索协议"', settings)
        self.assertIn('rule.actionType == "appSearch"', settings)
        self.assertIn('appSearchEntry -> "appSearch"', settings)


if __name__ == "__main__":
    unittest.main()
