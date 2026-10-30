"""Source guard for the first module switch. Runtime tests remain essential.

Run: python -m unittest tools.test_module_gate_wiring
"""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


def source(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


class ModuleGateWiringTest(unittest.TestCase):
    def test_core_catalog_does_not_offer_false_switches(self):
        catalog = source("native/android/ModuleCatalog.kt")
        self.assertIn('const val BROWSER = "browser"', catalog)
        self.assertEqual(catalog.count("canDisable = true"), 1)
        for name in ('"media"', '"rss"', '"notes"', '"todo"', '"ai"', '"home"', '"actions"'):
            self.assertIn(name, catalog)
        self.assertIn("MODULE_NOT_SWITCHABLE", catalog)
        self.assertIn("UNKNOWN_MODULE", catalog)

    def test_native_entrypoints_guard_browser(self):
        activity = source("native/android/BrowserActivity.kt")
        for event in ("onCreate", "onNewIntent", "onResume"):
            i = activity.index(f"override fun {event}(")
            self.assertIn(
                "ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)",
                activity[i:i + 490],
            )
        router = source("native/android/RouterEntryActivity.kt")
        pos = router.index("private fun openNativeBrowser(")
        self.assertIn(
            "ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)",
            router[pos:pos + 300],
        )
        home = source("native/android/OmniHomeActivity.kt")
        pos = home.index("private fun openBrowser()")
        self.assertIn(
            "ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)",
            home[pos:pos + 300],
        )

    def test_workspace_shows_real_errors_and_state(self):
        host = source("native/android/MainActivity.kt")
        for method in ("getModuleStates", "setModuleEnabled"):
            self.assertIn(f'"{method}" ->', host)
        self.assertIn('result.error("MODULE_DISABLED"', host)
        self.assertIn('"openNativeBrowser" -> if (!ModulePreferences.isEnabled', host)
        self.assertIn('"openRssReader" -> if (!ModulePreferences.isEnabled', host)
        self.assertIn('result.success(ModulePreferences.list(this))', host)
        flutter = source("lib/src/modules/module_center_page.dart")
        self.assertIn("'getModuleStates'", flutter)
        self.assertIn("'setModuleEnabled'", flutter)
        self.assertIn("if (_saving || !module.canDisable || !module.installed) return;", flutter)
        # Missing modules now show the installer before the switch branch.
        self.assertIn("trailing: !module.installed", flutter)
        self.assertRegex(flutter, r"if \(module\.canDisable\)\s*Switch\.adaptive\(")
        settings = source("lib/src/pages/router_settings_page.dart")
        self.assertIn("ModuleCenterPage()", settings)
        self.assertNotIn("ModulePreferences", source("lib/main.dart"))

    def test_bootstraps_copy_real_sources_and_tests(self):
        bash = source("scripts/bootstrap.sh")
        ps1 = source("scripts/bootstrap.ps1")
        for basename in ("ModuleCatalog.kt", "ModulePreferences.kt",
                         "ModuleCatalogChecks.kt", "ModuleCatalogTest.kt",
                         "ModulePreferencesTest.kt"):
            self.assertIn(basename, bash)
            self.assertIn(basename, ps1)

    def test_no_old_migration_in_module_store(self):
        prefs = source("native/android/ModulePreferences.kt")
        self.assertIn('omniflow_modules_v1', prefs)
        for forbidden in ("ContentDatabase", "ContentBridge", "Room",
                          "DocumentsWorkspace", "LegacyRoom", "deleteFile"):
            self.assertNotIn(forbidden, prefs)


if __name__ == "__main__":
    unittest.main()
