#!/usr/bin/env python3
"""Search S1+S2 source guards for the app-search adapter registry.

These verify versioned data, package visibility bounds and test-before-save
wiring. Android Gradle, JVM JUnit and device compatibility are separate gates.
"""
from pathlib import Path
import json
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app"
SRC = APP / "src/main/java/dev/omniflow/omniflow"
ASSET = APP / "src/main/assets/app_search_adapters_v1.json"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class S1S2AppAdapterTest(unittest.TestCase):
    def source(self, filename):
        return (SRC / filename).read_text(encoding="utf-8")

    def test_registry_has_only_carefully_labeled_candidates(self):
        value = json.loads(ASSET.read_text(encoding="utf-8"))
        self.assertEqual(value["schemaVersion"], 1)
        self.assertEqual(set(value), {"schemaVersion", "adapters"})
        self.assertGreaterEqual(len(value["adapters"]), 2)
        ids = {row["id"] for row in value["adapters"]}
        self.assertEqual(len(ids), len(value["adapters"]))
        for row in value["adapters"]:
            self.assertEqual(set(row), {
                "id", "name", "packageName", "urlTemplate", "evidence", "referenceUrl"
            })
            self.assertEqual(row["urlTemplate"].count("{query}"), 1)
            if row["id"] == "amap-poi-search":
                self.assertEqual(row["packageName"], "com.autonavi.minimap")
                self.assertEqual(row["urlTemplate"],
                                 "androidamap://poi?sourceApplication=OmniFlow&keywords={query}&dev=0")
                self.assertEqual(row["evidence"], "official_app_uri")
            else:
                self.assertTrue(row["urlTemplate"].startswith("https://"))
                self.assertIn(row["evidence"], {"official_web_url", "web_template_only"})
            self.assertNotIn("verified", row)
        self.assertTrue({"maps-search-url", "amap-poi-search", "google-play-app-search"} <= ids)

    def test_only_named_packages_are_declared_without_all_packages_permission(self):
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        packages = {x.get(ANDROID + "name") for x in root.findall("./queries/package")}
        bundled = json.loads(ASSET.read_text(encoding="utf-8"))["adapters"]
        self.assertTrue({x["packageName"] for x in bundled}.issubset(packages))
        permissions = {x.get(ANDROID + "name")
                       for x in root.findall("uses-permission")}
        self.assertEqual(permissions, {"android.permission.READ_CONTACTS",
                                       "android.permission.READ_CALENDAR", "android.permission.CAMERA"})
        self.assertNotIn("android.permission.QUERY_ALL_PACKAGES", permissions)

    def test_adapter_policy_remains_data_only_and_import_explicit(self):
        source = self.source("SearchAppAdapterRegistry.kt")
        self.assertIn('private const val ASSET = "app_search_adapters_v1.json"', source)
        self.assertIn("fun parse(raw: String): List<Adapter>", source)
        self.assertIn("fun replaceCustom(context: Context, raw: String): Int", source)
        self.assertIn("fun exportCustom(context: Context): String", source)
        self.assertIn("@Synchronized fun load(context: Context)", source)
        self.assertIn("private fun combined(base:", source)
        self.assertIn('value.urlTemplate.startsWith("https://")', source)
        self.assertIn('value.urlTemplate.split("{query}").size == 2', source)
        self.assertIn('require(row.opt(key) is String)', source)
        self.assertIn("value.referenceUrl.isNotBlank()", source)
        self.assertIn(".putString(KEY, raw).putString(NONCE, UUID.randomUUID().toString())",
                      source)
        self.assertIn("Load(base, ", source)  # corrupt custom JSON remains untouched
        self.assertNotIn("Runtime.getRuntime", source)
        self.assertNotIn("WebView", source)

    def test_probe_preserves_visibility_uncertainty_and_always_binds_package(self):
        source = self.source("SearchAppAdapterRegistry.kt")
        self.assertIn("enum class State { HANDLER_FOUND, NOT_VISIBLE_OR_MISSING", source)
        self.assertIn("queryIntentActivities(target, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_DISABLED_COMPONENTS)",
                      source)
        self.assertIn("Intent(Intent.ACTION_VIEW, uri).setPackage(adapter.packageName)",
                      source)
        self.assertIn("State.NOT_VISIBLE_OR_MISSING", source)
        self.assertIn("不代表不支持", self.source("SearchCatalogActivity.kt"))
        self.assertIn("不能据此认定关键词搜索成功",
                      self.source("SearchCatalogActivity.kt"))
        self.assertNotIn("startActivity(", source)

    def test_catalog_extends_standard_search_with_testable_templates(self):
        catalog = self.source("SearchEntryCatalog.kt")
        ui = self.source("SearchCatalogActivity.kt")
        self.assertIn("val adapterId: String? = null", catalog)
        self.assertIn("val testable: Boolean = detected", catalog)
        self.assertIn("SearchAppAdapterRegistry.load(context)", catalog)
        self.assertIn("SearchAppAdapterRegistry.probe(context, spec)", catalog)
        self.assertIn("testable = probe?.testable ?: true", catalog)
        self.assertIn('"public_deeplink"', catalog)
        self.assertIn("entry.adapterId != null", ui)
        self.assertIn("candidate.detected || candidate.testable", ui)
        self.assertIn("pendingTestId != entry.key", ui)
        self.assertIn("NativeRouteDispatch.execute(this, route)", ui)
        self.assertIn("SearchAppAdapterRegistry.requireCurrentSpec(", ui)
        self.assertIn("目标 App 是否真正展示了关键词", ui)
        self.assertIn("只打开 App", ui)

    def test_dispatch_is_package_bound_without_implicit_browser_fallback(self):
        dispatch = self.source("NativeRouteDispatch.kt")
        self.assertIn('rule.entryType == "public_deeplink" && resolved == null', dispatch)
        self.assertIn("require(target.component == null && target.getPackage() == pkg)", dispatch)
        self.assertIn("activity.startActivity(target)", dispatch)
        self.assertNotIn("startActivity(chooser", dispatch)
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        activities = {a.get(ANDROID + "name"): a.get(ANDROID + "theme")
                      for a in root.findall("./application/activity")}
        self.assertEqual(activities["dev.omniflow.omniflow.SearchMainActivity"],
                         "@style/SearchTransparentWindow")
        for name in ("SearchSettingsActivity", "SearchCatalogActivity"):
            self.assertEqual(activities["dev.omniflow.omniflow." + name],
                             "@style/Theme.OmniFlowSearch.SafePage")

    def test_management_import_is_confirmed_and_separate_from_route_store(self):
        ui = self.source("SearchSettingsActivity.kt")
        self.assertIn("导入应用搜索适配器 JSON（候选规则）", ui)
        self.assertIn("复制自定义适配器 JSON", ui)
        self.assertIn("private fun showAdapterImportDialog()", ui)
        self.assertIn('setPositiveButton("确认导入")', ui)
        self.assertIn("SearchAppAdapterRegistry.replaceCustom(", ui)
        self.assertIn("SearchAppAdapterRegistry.exportCustom(", ui)
        self.assertIn("NativeRouteStore.update(applicationContext)", ui)
        self.assertIn("SearchRuleEditPolicy.reconcile(", ui)

    def test_version_is_new_candidate_not_old_build(self):
        build = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", build).group(1)), 17)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')
        junit = (APP / "src/test/java/dev/omniflow/omniflow/"
                 "SearchAppAdapterRegistryTest.kt").read_text(encoding="utf-8")
        self.assertIn("class SearchAppAdapterRegistryTest", junit)
        self.assertIn("validBundledCandidateDoesNotClaimAppSearchIsVerified", junit)


if __name__ == "__main__":
    unittest.main()
