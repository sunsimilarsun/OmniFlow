#!/usr/bin/env python3
"""Source/XML guards only. Not Android compilation, instrumentation, or visual acceptance."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app/src/main"
SRC = APP / "java/dev/omniflow/omniflow"
NS = "{http://schemas.android.com/apk/res/android}"


class SearchAccessSourceTest(unittest.TestCase):
    def read(self, name):
        return (SRC / name).read_text(encoding="utf-8")

    def test_manifest_service_permissions(self):
        services = ET.parse(APP / "AndroidManifest.xml").findall("application/service")
        self.assertEqual(len(services), 4)
        for item in services:
            if item.get(NS + "name") == "dev.omniflow.omniflow.MessagingSearchAccessibilityService":
                self.assertEqual(item.get(NS + "permission"), "android.permission.BIND_ACCESSIBILITY_SERVICE")
                metadata = item.find("meta-data")
                self.assertEqual(metadata.get(NS + "resource"), "@xml/messaging_search_fill")
                config = ET.parse(APP / "res/xml/messaging_search_fill.xml").getroot()
                self.assertEqual(set(config.get(NS + "packageNames").split(",")), {"com.tencent.mobileqq", "com.tencent.mm"})
                self.assertEqual(config.get(NS + "accessibilityEventTypes"), "typeWindowStateChanged")
                self.assertEqual(config.get(NS + "accessibilityFlags"), "flagReportViewIds")
                continue
            expected = ("android.permission.BIND_SPEECH_RECOGNITION"
                if item.get(NS + "name").endswith("RecognitionService")
                else "android.permission.BIND_VOICE_INTERACTION")
            self.assertEqual(item.get(NS + "permission"), expected)

    def test_no_new_runtime_or_global_permissions(self):
        root = ET.parse(APP / "AndroidManifest.xml").getroot()
        self.assertEqual({x.get(NS + "name") for x in root.findall("uses-permission")},
            {"android.permission.READ_CONTACTS", "android.permission.READ_CALENDAR", "android.permission.CAMERA"})
        categories = {x.get(NS + "name") for x in root.findall(".//category")}
        self.assertNotIn("android.intent.category.HOME", categories)

    def test_assistant_xml_resolves_declared_services(self):
        meta = ET.parse(APP / "res/xml/search_voice_interaction.xml").getroot()
        root = ET.parse(APP / "AndroidManifest.xml").getroot()
        names = {x.get(NS + "name") for x in root.findall("application/service")}
        self.assertIn(meta.get(NS + "sessionService"), names)
        self.assertIn(meta.get(NS + "recognitionService"), names)
        self.assertEqual(meta.get(NS + "supportsAssist"), "true")
        self.assertEqual(meta.get(NS + "supportsLaunchVoiceAssistFromKeyguard"), "false")

    def test_user_entrypoints_remain_bounded(self):
        activities = ET.parse(APP / "AndroidManifest.xml").findall("application/activity")
        private = {x.get(NS + "name").split(".")[-1] for x in activities if x.get(NS + "exported") == "false"}
        self.assertTrue({"SearchSettingsHubActivity", "SearchIconSettingsActivity", "SearchPersonalActivity", "SearchBackupActivity"} <= private)
        self.assertEqual([x.get(NS + "name") for x in activities if x.get(NS + "exported") == "true"],
            ["dev.omniflow.omniflow.SearchMainActivity"])

    def test_main_transparent_host_theme(self):
        activities = ET.parse(APP / "AndroidManifest.xml").findall("application/activity")
        for a in activities:
            if a.get(NS + "name").split(".")[-1] == "SearchMainActivity":
                self.assertEqual(a.get(NS + "theme"), "@style/SearchTransparentWindow")
            elif a.get(NS + "name").split(".")[-1] in ("SearchAccessActivity", "SearchShortcutsActivity"):
                self.assertEqual(a.get(NS + "theme"), "@style/Theme.OmniFlowSearch.SafePage")
        styles = ET.parse(APP / "res/values/search_transparent_styles.xml")
        host = styles.find("style[@name='SearchTransparentWindow']")
        attrs = {x.get("name"): x.text for x in host.findall("item")}
        self.assertEqual(attrs["android:windowBackground"], "@android:color/transparent")
        self.assertEqual(attrs["android:windowIsTranslucent"], "true")
        self.assertEqual(attrs["android:backgroundDimEnabled"], "false")

    def test_full_window_blur_removed(self):
        main = self.read("SearchMainActivity.kt")
        self.assertNotIn("palette.backdrop", main)
        self.assertNotIn("palette.fallbackBackdrop", main)
        self.assertEqual(re.findall(r"window\.setBackgroundBlurRadius\(([^)]+)\)", main), ["0"])

    def test_component_layers_do_not_intercept_input(self):
        code = self.read("SearchComponentGlass.kt")
        for field in ("TYPE_APPLICATION_MEDIA", "FLAG_NOT_FOCUSABLE", "FLAG_NOT_TOUCHABLE", "MAX_GLASS_WINDOWS"):
            self.assertIn(field, code)
        self.assertNotIn("TYPE_APPLICATION_OVERLAY", code)
        self.assertIn("setBackgroundBlurRadius(dp(20))", code)

    def test_blur_lifecycle_and_fallback(self):
        code = self.read("SearchComponentGlass.kt")
        for field in ("removeCrossWindowBlurEnabledListener", "removeOnPreDrawListener", "dialog.dismiss()", "notify(false)"):
            self.assertIn(field, code)
        main = self.read("SearchMainActivity.kt")
        self.assertIn("override fun onPause()", main)
        self.assertIn("componentGlass.stop()", main)

    def test_assistant_is_real_service_not_only_role_label(self):
        code = self.read("SearchAssistantAccess.kt")
        for token in ("isActiveService", "hasShortcutHostPermission", "isRoleHeld", "createRequestRoleIntent"):
            self.assertIn(token, code)
        self.assertNotIn("Settings.Secure.put", code)

    def test_assistant_no_screen_or_microphone_collection(self):
        for filename in ("SearchVoiceInteractionService.kt", "SearchVoiceSessionService.kt"):
            code = self.read(filename)
            self.assertIn("setDisabledShowContext", code)
            self.assertNotIn("onHandleAssist", code)
            self.assertNotIn("onHandleScreenshot", code)
        self.assertIn("ERROR_CLIENT", self.read("SearchRecognitionService.kt"))

    def test_extended_flags_with_api_and_role_guards(self):
        code = self.read("NativeShortcutSearch.kt")
        self.assertIn("Build.VERSION.SDK_INT >= 30", code)
        self.assertIn("FLAG_MATCH_CACHED", code)
        self.assertIn("Build.VERSION.SDK_INT >= 28", code)
        self.assertIn("includeOtherLauncherPins", code)
        self.assertIn("FLAG_MATCH_PINNED_BY_ANY_LAUNCHER", code)

    def test_snapshot_records_truncation_and_revocation(self):
        code = self.read("NativeShortcutSearch.kt")
        for token in ("returnedCount", "usableCount", "truncated", "fallbackReason", "valid.size > bounded.size"):
            self.assertIn(token, code)
        self.assertGreaterEqual(code.count("if (!source.permitted())"), 2)
        self.assertIn(":$activeAssistant", code)

    def test_directory_uses_all_three_sources_not_preview_functions(self):
        code = self.read("SearchShortcutDirectory.kt")
        for token in ("NativeShortcutSearch.snapshot", "NativePickedShortcutStore.load", "NativeRouteStore.loadAll"):
            self.assertIn(token, code)
        self.assertNotIn(".take(8)", code)
        self.assertNotIn("NativeLocalSearch.search(", code)
        self.assertIn("bindConfiguredRoute(rule)", code)

    def test_directory_scope_is_not_bypassed(self):
        code = self.read("SearchShortcutDirectory.kt")
        self.assertIn("if (!prefs.scopes.apps)", code)
        ui = self.read("SearchShortcutsActivity.kt")
        self.assertIn("OmniUiPreferences.read(applicationContext).scopes.apps", ui)
        self.assertIn("NativeStaticShortcutStore.openAsync", ui)
        self.assertIn("NativeLocalSearch.openInSession(activity, item, isCurrentSession, completed)",
                      self.read("NativeStaticShortcutStore.kt"))

    def test_directory_changes_and_cancellation(self):
        code = self.read("SearchShortcutsActivity.kt")
        for token in ("registerCallback", "unregisterCallback", "signal?.cancel()", "generation != current", "SearchAccessPolicy.page"):
            self.assertIn(token, code)

    def test_root_only_explicit_fixed_diagnostic(self):
        code = self.read("SearchRootProbe.kt")
        self.assertIn('ProcessBuilder("su", "-c", "id -u")', code)
        self.assertIn("timeoutMillis: Long = 30_000L", code)
        self.assertIn("timeoutMillis in 1..60_000L", code)
        self.assertIn("Status.TIMEOUT", code)
        self.assertIn("Status.CANCELLED", code)
        self.assertIn("it.destroy()", code)
        main = self.read("SearchMainActivity.kt")
        self.assertNotIn("SearchRootProbe.run", main)
        access = self.read("SearchAccessActivity.kt")
        self.assertIn('else "获取 / 验证 Root 权限") {', access)
        self.assertIn('private fun startRootVerification()', access)
        self.assertIn('when (authorizationRequest.consume())', access)
        policy = self.read("SearchPermissionPolicy.kt")
        self.assertIn('if (restored) null', policy)
        self.assertIn('pending.also { pending = null }', policy)
        self.assertNotIn("SearchRootProbe.verify()", main)

    def test_menu_and_result_link_to_directory(self):
        code = self.read("SearchMainActivity.kt")
        self.assertIn('SearchSettingsNavigation.product(this, "permissions")', code)
        self.assertIn("SearchSettingsNavigation.access(this", self.read("SearchProductActivity.kt"))
        self.assertIn("Intent(context, SearchAccessActivity::class.java)", self.read("SearchSettingsNavigation.kt"))
        self.assertIn("SearchShortcutsActivity::class.java", code)
        self.assertIn("查看全部快捷方式", code)
        self.assertIn("selected = false", code)
        self.assertIn("directTarget = true", code)

    def test_version_advanced(self):
        build = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", build).group(1)), 14)
        self.assertRegex(build, r'versionName = "[0-9]+\.[0-9]+\.[0-9]+-dev"')


if __name__ == "__main__":
    unittest.main()
