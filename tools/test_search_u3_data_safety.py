#!/usr/bin/env python3
"""U3 Search storage-safety and lifecycle source contracts.

Static guards only; real Android instrumentation, APK and on-device
upgrade/rotation/permission checks must be reported separately.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "apps/search/app/src/main"
SRC = MAIN / "java/dev/omniflow/omniflow"
JUNIT = ROOT / "apps/search/app/src/test/java/dev/omniflow/omniflow"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class SearchU3DataSafetyTest(unittest.TestCase):
    def source(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_explicit_bulk_replace_and_sort_do_not_merge_stale_changes(self):
        policy = self.source("SearchRuleEditPolicy.kt")
        settings = self.source("SearchSettingsActivity.kt")
        self.assertIn("enum class Operation { INCREMENTAL, REORDER, REPLACE_ALL }", policy)
        self.assertIn("if (operation != Operation.INCREMENTAL)", policy)
        self.assertIn("if (latest != observed) conflict()", policy)
        self.assertIn("SearchRuleEditPolicy.Operation.REPLACE_ALL", settings)
        self.assertIn("SearchRuleEditPolicy.Operation.REORDER", settings)
        self.assertIn("SearchRuleEditPolicy.reconcile(observed, updated, latest, operation)",
                      settings)

    def test_no_unguarded_whole_snapshot_writes_from_settings(self):
        settings = self.source("SearchSettingsActivity.kt")
        store = self.source("NativeRouteStore.kt")
        self.assertIn("NativeRouteStore.update(applicationContext) { latest ->", settings)
        self.assertIn("@Synchronized fun update(context: Context", store)
        self.assertNotIn("NativeRouteStore.save(applicationContext, updated)", settings)
        self.assertIn("val observed = rules.toList()", settings)

    def test_serialized_rules_have_strict_types_and_legacy_support(self):
        store = self.source("NativeRouteStore.kt")
        self.assertIn('schemaVersion = root.opt("schemaVersion")', store)
        self.assertIn('schemaVersion is Int', store)
        self.assertIn('require(json.opt(key) is String)', store)
        self.assertIn('require(json.opt(key) is Boolean)', store)
        self.assertIn("upgradeLegacyRule(Rule(", store)
        self.assertIn('rule.actionType != "appSearch"', store)
        self.assertIn('rules.any { it.manualSearchPage } -> 4', store)
        self.assertIn('rules.any { it.advancedAction } -> 3', store)
        self.assertIn('schemaVersion in 1..5', store)
        self.assertIn('rules.any { it.searchPageFill != null } -> 5', store)

    def test_commits_retry_to_disk_and_corruption_never_silently_disappears(self):
        store = self.source("NativeRouteStore.kt")
        self.assertIn("WRITE_NONCE", store)
        self.assertIn("UUID.randomUUID().toString()", store)
        self.assertIn("recoverCorruptedWithBackup(context: Context)", store)
        self.assertIn(".putString(CORRUPT_BACKUP, damaged)", store)
        self.assertIn(".putString(KEY, replacement)", store)
        self.assertIn("exportCorruptBackup(context: Context)", store)
        self.assertIn("require(runCatching { decode(damaged) }.isFailure)", store)
        self.assertIn("prefs.getString(CORRUPT_BACKUP, null) == null", store)
        settings = self.source("SearchSettingsActivity.kt")
        self.assertIn("备份损坏规则后恢复默认", settings)
        self.assertIn("复制当前原始规则 JSON", settings)
        self.assertIn("复制此前隔离的损坏规则备份", settings)
        self.assertIn("NativeRouteStore.recoverCorruptedWithBackup(applicationContext)", settings)

    def test_user_shortcuts_use_target_deduplication_and_guard_deletion(self):
        shortcuts = self.source("NativePickedShortcutStore.kt")
        settings = self.source("SearchSettingsActivity.kt")
        self.assertIn("existingRequest(rows, requestId, draft, name)", shortcuts)
        self.assertIn("existingTarget(rows, draft)", shortcuts)
        self.assertNotIn("existingTarget(rows, draft)?.let { return it }", shortcuts)
        self.assertIn("internal fun requireSameEntry(", shortcuts)
        self.assertIn("require(current == expected)", shortcuts)
        self.assertIn("NativePickedShortcutStore.delete(applicationContext, entry.id, entry)", settings)
        self.assertIn("相同快捷入口已经存在，未重复添加", settings)
        self.assertIn("NativePickedShortcutStore.resolve(", self.source("NativeLocalSearch.kt"))

    def test_permissions_are_checked_per_query_and_not_widened(self):
        local = self.source("NativeLocalSearch.kt")
        self.assertIn("context.checkSelfPermission(permission)", local)
        self.assertIn("granted(context, Manifest.permission.READ_CONTACTS)", local)
        self.assertIn("granted(context, Manifest.permission.READ_CALENDAR)", local)
        self.assertIn("providerState(scopes.contacts, contactsGranted, term)", local)
        self.assertIn("providerState(scopes.calendar, calendarGranted, term)", local)
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        perms = {x.get(ANDROID+"name") for x in root.findall("uses-permission")}
        self.assertEqual(perms, {"android.permission.READ_CONTACTS",
                                 "android.permission.READ_CALENDAR", "android.permission.CAMERA"})

    def test_glass_window_and_direct_dock_are_unchanged(self):
        root = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        activity = {x.get(ANDROID+"name"): x.get(ANDROID+"theme")
                    for x in root.findall("./application/activity")}
        self.assertEqual(activity["dev.omniflow.omniflow.SearchMainActivity"],
                         "@style/SearchTransparentWindow")
        for page in ("SearchSettingsActivity", "SearchCatalogActivity"):
            self.assertEqual(activity["dev.omniflow.omniflow."+page],
                             "@style/Theme.OmniFlowSearch.SafePage")
        main = self.source("SearchMainActivity.kt")
        self.assertIn("selected = false", main)
        self.assertIn("directTarget = true", main)
        self.assertIn("SearchSourcePolicy.defaultId(", main)

    def test_u3_junit_sources_present(self):
        junit = (JUNIT / "SearchU3DataSafetyTest.kt").read_text(encoding="utf-8")
        self.assertIn("bulkImportWithOneRuleChangeStillRejectsConcurrentAddition", junit)
        self.assertIn("savedJsonRejectsInvalidBooleanTypes", junit)
        self.assertIn("choosingAnIdenticalShortcutTwiceReusesTheExistingIdentity", junit)
        self.assertIn("staleShortcutDeletionDoesNotRemoveAnotherIdentity", junit)
        self.assertIn("revokingRuntimePermissionsCannotEnableContactOrCalendarSearch", junit)
        self.assertTrue((JUNIT / "SearchRuleEditPolicyTest.kt").exists())
        build = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", build).group(1)), 13)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')
        collector = (ROOT / "scripts/collect_search_u3_device_evidence.ps1").read_text(
            encoding="utf-8")
        self.assertIn("adb", collector)
        self.assertNotIn("adb install", collector)
        self.assertNotIn("pm clear", collector)
        self.assertNotIn("workflow_dispatch", collector)

if __name__ == "__main__":
    unittest.main()
