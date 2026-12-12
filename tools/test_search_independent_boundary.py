#!/usr/bin/env python3
"""Search standalone source boundary checks. Run: python3 -m unittest tools/test_search_independent_boundary.py"""
from __future__ import annotations

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps" / "search"
SRC = APP / "app" / "src" / "main" / "java" / "dev" / "omniflow" / "omniflow"
MANIFEST = APP / "app" / "src" / "main" / "AndroidManifest.xml"


class IndependentSearchBoundaryTest(unittest.TestCase):
    def test_project_is_standalone_native_apk(self):
        build = (APP / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        root = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('applicationId = "dev.omniflow.search"', build)
        self.assertIn('namespace = "dev.omniflow.search"', build)
        self.assertIn("compileSdk = 36", build)
        self.assertIn("targetSdk = 36", build)
        self.assertIn("minSdk = 24", build)
        self.assertIn('"com.android.application"', root)
        for banned in ("flutter", "media3", "zip_probe", "module_center",
                       "implementation(project(\":apps:"):
            self.assertNotIn(banned, (root + build).lower())

    def test_manifest_only_exposes_search_user_entrypoints(self):
        root = ET.parse(MANIFEST).getroot()
        ns = "{http://schemas.android.com/apk/res/android}"
        application = root.find("application")
        self.assertIsNotNone(application)
        self.assertEqual(application.get(ns + "allowBackup"), "false")
        perms = {x.get(ns + "name") for x in root.findall("uses-permission")}
        self.assertEqual(perms, {
            "android.permission.READ_CONTACTS",
            "android.permission.READ_CALENDAR", "android.permission.CAMERA"
        })
        activities = application.findall("activity")
        names = {x.get(ns + "name") for x in activities}
        self.assertEqual(names, {
            "dev.omniflow.omniflow.SearchMainActivity",
            "dev.omniflow.omniflow.SearchSettingsActivity",
            "dev.omniflow.omniflow.SearchCatalogActivity",
            "dev.omniflow.omniflow.SearchPageSetupActivity",
            "dev.omniflow.omniflow.SearchAccessActivity",
            "dev.omniflow.omniflow.SearchShortcutsActivity",
            "dev.omniflow.omniflow.SearchProductActivity",
            "dev.omniflow.omniflow.SearchPersonalActivity",
            "dev.omniflow.omniflow.SearchBackupActivity",
            "dev.omniflow.omniflow.SearchSettingsHubActivity",
            "dev.omniflow.omniflow.SearchIconSettingsActivity",
            "dev.omniflow.omniflow.SearchAppearanceEditorActivity",
            "dev.omniflow.omniflow.SearchQuickActionsActivity",
            "dev.omniflow.omniflow.SearchAdvancedActionsActivity",
            "dev.omniflow.omniflow.SearchQrActivity",
            "dev.omniflow.omniflow.SearchTextSelectionActivity"
        })
        services = {item.get(ns + "name"): item for item in application.findall("service")}
        expected_permissions = {
            "dev.omniflow.omniflow.SearchVoiceInteractionService": "android.permission.BIND_VOICE_INTERACTION",
            "dev.omniflow.omniflow.SearchVoiceSessionService": "android.permission.BIND_VOICE_INTERACTION",
            "dev.omniflow.omniflow.SearchRecognitionService": "android.permission.BIND_SPEECH_RECOGNITION",
            "dev.omniflow.omniflow.MessagingSearchAccessibilityService": "android.permission.BIND_ACCESSIBILITY_SERVICE",
        }
        self.assertEqual({name: item.get(ns + "permission") for name, item in services.items()}, expected_permissions)
        for item in services.values():
            self.assertEqual(item.get(ns + "exported"), "true")
        self.assertFalse(application.findall("provider"))
        self.assertFalse(application.findall("receiver"))
        self.assertEqual(sum(x.get(ns + "exported") == "true" for x in activities), 1)
        self.assertEqual(sum(x.get(ns + "exported") == "false" for x in activities), len(names) - 1)
        self.assertEqual(next(x for x in activities if
            x.get(ns + "name") == "dev.omniflow.omniflow.SearchCatalogActivity"
        ).get(ns + "exported"), "false")

    def test_no_core_or_optional_module_business_symbols(self):
        forbidden = [
            r"\bOptionalFeaturePorts\b", r"\bModulePreferences\b",
            r"\bWorkspaceDestination\b", r"\bWorkspaceIntentContracts\b",
            r"\bFlutterEngine\b", r"\bMainActivity\s*::class",
            r"\bZipProbeRuntime\b", r"\bBrowserHostActivity\b",
            r"\bMediaPlaybackService\b", r"\bDocumentsWorkspaceBridge\b",
            r"\bTodoStore\b", r"import\s+dev\.omniflow\.omniflow\.content\.",
        ]
        files = list(SRC.glob("*.kt"))
        self.assertGreaterEqual(len(files), 15)
        for file in files:
            code = file.read_text(encoding="utf-8")
            for pattern in forbidden:
                self.assertIsNone(re.search(pattern, code),
                    f"{file.name} references forbidden {pattern}")

    def test_search_owns_persistent_rules_not_old_flutter_datastore(self):
        store = (SRC / "NativeRouteStore.kt").read_text(encoding="utf-8")
        self.assertIn('"search_rules_v1"', store)
        self.assertIn("fun save(context: Context, rules: List<Rule>)", store)
        self.assertIn("fun importJson(context: Context, raw: String)", store)
        self.assertNotIn("FlutterSharedPreferences", store)
        self.assertNotIn("PreferenceProtoReader", store)
        self.assertNotIn("filesDir", store)

    def test_app_has_real_search_and_settings_screens(self):
        main = (SRC / "SearchMainActivity.kt").read_text(encoding="utf-8")
        settings = (SRC / "SearchSettingsActivity.kt").read_text(encoding="utf-8")
        self.assertIn("FloatingSearchPanel(", main)
        self.assertIn("NativeLocalSearch.searchJoint(", main)
        self.assertIn("SearchQueryParser.parse(", main)
        self.assertIn("UnifiedSearchRanking.order(", main)
        self.assertIn("NativeRouteDispatch.execute(", main)
        self.assertIn("NativeRouteStore.update(", settings)
        self.assertIn("requestPermissions(", settings)
        self.assertIn("fun showEditor(", settings)

    def test_configured_deep_links_never_escape_selected_app(self):
        rule = (SRC / "NativeRouteStore.kt").read_text(encoding="utf-8")
        policy = (SRC / "RouterOpenConfig.kt").read_text(encoding="utf-8")
        dispatch = (SRC / "NativeRouteDispatch.kt").read_text(encoding="utf-8")
        native_search = (SRC / "NativeLocalSearch.kt").read_text(encoding="utf-8")
        settings = (SRC / "SearchSettingsActivity.kt").read_text(encoding="utf-8")
        activity = (SRC / "SearchMainActivity.kt").read_text(encoding="utf-8")
        tests = (ROOT / "apps/search/app/src/test/java/dev/omniflow/omniflow"
                 / "SearchDeepLinkShortcutTest.kt").read_text(encoding="utf-8")
        self.assertIn('rule == selected.configuredRule', native_search)
        self.assertIn('route.rule.advancedAction', native_search)
        self.assertIn('actionType !in setOf("url", "activity", "deepLink")', policy)
        self.assertIn('r.actionType == "deepLink"', rule)
        self.assertIn('if (rule.browsableShortcut)', dispatch)
        self.assertIn('addCategory(Intent.CATEGORY_BROWSABLE)', dispatch)
        self.assertIn("setPackage(rule.packageName)", dispatch)
        self.assertIn("rule == selected.configuredRule", native_search)
        self.assertIn("private fun requestShortcutQuery(", native_search)
        self.assertIn("从已安装应用选择目标包名", settings)
        self.assertIn("private fun pickInstalledSearchApp(", settings)
        self.assertIn("按应用名或包名筛选", settings)
        self.assertIn("fun dangerousSchemesAndSensitiveParametersAreNotImportable()", tests)
        self.assertNotIn("QUERY_ALL_PACKAGES", dispatch)

    def test_explicit_build_does_not_start_actions(self):
        for name in ("build_search.sh", "build_search.ps1"):
            script = (ROOT / "scripts" / name).read_text(encoding="utf-8").lower()
            self.assertNotIn("gh workflow run", script)
            self.assertNotIn("workflow_dispatch", script)
            self.assertNotIn("github actions", script)
            self.assertIn("assembledebug", script)


if __name__ == "__main__":
    unittest.main()
