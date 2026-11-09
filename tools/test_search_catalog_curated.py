"""Wiring checks for opt-in discovery; JVM tests exercise selection and saved projections."""
from pathlib import Path
import unittest

SRC = Path(__file__).resolve().parents[1] / "apps/search/app/src/main/java/dev/omniflow/omniflow"


class SearchCuratedCatalogTest(unittest.TestCase):
    def test_lightweight_loader_does_not_enumerate_device_sources(self):
        source = (SRC / "SearchEntryCatalog.kt").read_text(encoding="utf-8")
        curated = source.split("fun curated(", 1)[1].split("fun discover(", 1)[0]
        for scan in ("visibleLaunchers(", "NativeStaticShortcuts.scan(",
                     "NativeAppSearchDiscovery.discover(", "NativeShortcutPicker.discover(",
                     "NativeShortcutSearch.snapshot(", "SearchPublicAppActions.discover("):
            self.assertNotIn(scan, curated)
        for saved in ("NativePickedShortcutStore.load(context)",
                      "NativeStaticShortcutStore.load(context)", "NativeSystemShortcutStore.load(context)"):
            self.assertIn(saved, curated)
        self.assertIn("probeFunction(context, it)", curated)
        self.assertIn("testable = probe.testable", curated)
        self.assertIn("testable = probe?.testable ?: true", curated)
        self.assertIn("NativeAppSearchDiscovery.snapshot(context, cancellation)", curated)
        self.assertIn('spec.evidence != "web_template_only"', curated)

    def test_scan_requires_explicit_action_and_resume_keeps_trial_identity(self):
        source = (SRC / "SearchCatalogActivity.kt").read_text(encoding="utf-8")
        self.assertEqual(1, source.count("fetch(discoverDevice = true)"))
        self.assertIn("private fun fetch(discoverDevice: Boolean = false)", source)
        self.assertIn("SearchCatalogLoadPolicy.discovery(discoverDevice)", source)
        self.assertIn("SearchEntryCatalog.curated(applicationContext, rules, cancellation)", source)
        resume = source.split("override fun onResume()", 1)[1].split("override fun onPause()", 1)[0]
        self.assertIn("fetch()", resume)
        self.assertNotIn("true", resume.split("fetch()", 1)[1])
        self.assertIn('getBundle("catalog_trial_entry")', source)
        self.assertIn('putBundle("catalog_trial_entry"', source)
        self.assertIn("pendingTestId != entry.key || !matchesTrial(entry)", source)
        self.assertIn("SearchAppAdapterRegistry.requireCurrentSpec", source)
        self.assertIn("NativeStaticShortcutStore.saveConfirmed", source)

    def test_saved_routes_use_existing_revalidation_and_no_new_store(self):
        source = (SRC / "SearchCatalogActivity.kt").read_text(encoding="utf-8")
        self.assertIn("NativeStaticShortcutStore.openAsync(this, action.item,", source)
        self.assertIn("NativeSystemShortcutStore.openAsync(this, ref,", source)
        self.assertIn("FunctionAction.Open", source)
        self.assertIn("未验证 · 需试运行后确认", source)
        self.assertIn("已保存 · 当前可用性在打开时核验", source)
        self.assertNotIn("getSharedPreferences", source)


if __name__ == "__main__":
    unittest.main()
