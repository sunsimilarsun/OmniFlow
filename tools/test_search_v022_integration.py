#!/usr/bin/env python3
"""Source guards for v0.22 integration; not Android/Gradle or device tests."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app/src/main"
SRC = APP / "java/dev/omniflow/omniflow"

class SearchUnifiedIntegrationTest(unittest.TestCase):
    def read(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_public_protocol_and_minimal_manifest(self):
        root = ET.parse(APP / "AndroidManifest.xml").getroot()
        ns = "{http://schemas.android.com/apk/res/android}"
        self.assertNotIn("android.permission.QUERY_ALL_PACKAGES",
            [p.get(ns+"name") for p in root.findall("uses-permission")])
        actions = {i.get(ns+"name") for i in
            root.findall("./queries/intent/action")}
        self.assertIn("android.intent.action.CREATE_SHORTCUT", actions)
        self.assertIn("android.intent.action.SEARCH", actions)
        activities = root.findall("./application/activity")
        private = {a.get(ns+"name").split(".")[-1] for a in activities if a.get(ns+"exported") == "false"}
        self.assertTrue({"SearchPersonalActivity", "SearchBackupActivity", "SearchSettingsHubActivity", "SearchIconSettingsActivity"} <= private)
        self.assertEqual(sum(a.get(ns+"exported") == "true"
            for a in activities), 1)
        self.assertEqual(sum(a.get(ns+"exported") == "false"
            for a in activities), len(activities) - 1)

    def test_catalog_uses_v2_query_sources(self):
        catalog = self.read("SearchEntryCatalog.kt")
        store = self.read("NativeRouteStore.kt")
        self.assertIn('"app_search"', catalog)
        self.assertIn('entryType = "public_activity"', catalog)
        self.assertIn('intentAction = Intent.ACTION_SEARCH', catalog)
        self.assertNotIn('"appSearch"', catalog)
        self.assertIn('fun update(context: Context', store)
        self.assertIn('rules.any { it.manualSearchPage } -> 4', store)
        self.assertIn('rules.any { it.advancedAction } -> 3', store)
        self.assertIn('schemaVersion in 1..5', store)
        self.assertIn('rules.any { it.searchPageFill != null } -> 5', store)
        self.assertIn("upgradeLegacyRule", store)
        self.assertIn('showInDock = false', catalog)

    def test_shortcut_selection_requires_user_confirmation(self):
        settings = self.read("SearchSettingsActivity.kt")
        picker = self.read("NativeShortcutPicker.kt")
        selected = self.read("NativePickedShortcutStore.kt")
        results = self.read("NativeLocalSearch.kt")
        self.assertIn("Intent.ACTION_CREATE_SHORTCUT", picker)
        self.assertIn("showShortcutSaveDialog", settings)
        self.assertIn("onActivityResult", settings)
        self.assertIn("NativePickedShortcutStore.resolve", results)
        self.assertIn('Item("picked_shortcut"', results)
        self.assertIn("validMetadata", selected)
        self.assertIn("selector == null", selected)
        self.assertIn("clipData == null", selected)

    def test_public_app_search_is_test_first_and_scoped(self):
        ui = self.read("SearchCatalogActivity.kt")
        protocol = self.read("NativeAppSearchDiscovery.kt")
        dispatch = self.read("NativeRouteDispatch.kt")
        self.assertIn("entry.requiresTest", ui)
        self.assertIn("showTestResult()", ui)
        self.assertIn("isAvailable(", protocol)
        self.assertIn("SearchManager", protocol)
        self.assertIn('"public_activity"', dispatch)
        self.assertIn("NativeAppSearchDiscovery.standardTarget(activity, requested)", dispatch)
        self.assertIn("intent.setComponent(receiver)", dispatch)
        self.assertIn("require(target.packageName == component.packageName)", protocol)
        self.assertIn("require(canAccess(target))", protocol)
        self.assertIn("canAccess: (ComponentName) -> Boolean = { accessible(context, it) }", protocol)
        self.assertIn("declaredSearchTarget(context, search, component) { readPublic(it) != null }", protocol)
        self.assertIn("it.exported && it.enabled", protocol)
        self.assertIn("it.applicationInfo?.enabled == true", protocol)
        self.assertIn('rule.entryType == "public_intent" && standardQuery', dispatch)
        self.assertIn("bindKeywordReceiver(activity, target, ComponentName(pkg, resolved.name), true,", dispatch)
        self.assertIn("standardQuery && requireDeclaredStandard", dispatch)

    def test_source_dock_remains_immediate_search_only(self):
        policy = self.read("SearchSourcePolicy.kt")
        main = self.read("SearchMainActivity.kt")
        self.assertIn("acceptsQuery(actionType", policy)
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn('"picked_shortcut"', main)

    def test_contact_single_hanzi_and_bounded_fallback(self):
        code = self.read("NativeLocalSearch.kt")
        self.assertIn("shortQueryAllowed", code)
        self.assertIn("Character.UnicodeScript.HAN", code)
        self.assertIn('LIKE ? ESCAPE', code)
        self.assertIn("found.size < limit", code)
        self.assertIn("scanned < scanLimit", code)
        self.assertIn("budget?.remaining != 0", code)
        self.assertIn("SearchCandidatePolicy.CONTACT_ROWS_PER_QUERY", code)
        self.assertIn("budget?.consume()", code)

if __name__ == "__main__":
    unittest.main()
