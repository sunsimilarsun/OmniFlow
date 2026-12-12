import tempfile
import unittest
import zipfile
from pathlib import Path
from tools.measure_search_performance import apk_report, frame_report, percentile, startup_total_ms

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "apps/search/app/src/main/java/dev/omniflow/omniflow"


class SearchPerformanceTest(unittest.TestCase):
    def test_percentiles(self):
        self.assertIsNone(percentile([], 95))
        self.assertEqual(3, percentile([3, 1, 2], 95))
        self.assertEqual(2, percentile([3, 1, 2], 50))

    def test_startup_sample(self):
        self.assertEqual(123, startup_total_ms("Status: ok\nTotalTime: 123\nWaitTime: 140\n"))

    def test_missing_or_failed_startup_is_not_zero(self):
        for text in ["Status: ok\n", "Status: error\nTotalTime: 123\n", ""]:
            with self.assertRaises(ValueError):
                startup_total_ms(text)

    def test_frames_not_fps(self):
        text = "Flags,IntendedVsync,FrameCompleted,\n0,1000000,11000000,\n0,1000000,21000000,\n"
        report = frame_report(text, 120)
        self.assertEqual(2, report["frame_samples"])
        self.assertEqual(20, report["p95_frame_ms"])
        self.assertEqual(1, report["over_budget_proxy_fraction"])
        self.assertNotIn("fps", report)

    def test_bad_frames_excluded(self):
        text = "Flags,IntendedVsync,FrameCompleted\n1,1,10\n0,10,1\n0,0,10\n0,1,9223372036854775807\n"
        report = frame_report(text, 60)
        self.assertEqual(0, report["frame_samples"])
        self.assertEqual(4, report["discarded_samples"])
        self.assertIsNone(report["p95_frame_ms"])

    def test_bad_refresh_rate_rejected(self):
        for rate in [0, -1, float("inf"), float("nan")]:
            with self.assertRaises(ValueError):
                frame_report("", rate)

    def test_apk_breakdown_without_extraction(self):
        with tempfile.TemporaryDirectory() as temporary:
            apk = Path(temporary) / "sample.apk"
            with zipfile.ZipFile(apk, "w", zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("classes.dex", b"x" * 100)
                archive.writestr("res/values/test", b"y" * 20)
                archive.writestr("assets/adapter.json", b"{}")
                archive.writestr("lib/arm64-v8a/test.so", b"z" * 40)
            report = apk_report(apk)
            self.assertEqual(["arm64-v8a"], report["native_abis"])
            self.assertEqual(100, report["groups"]["dex"]["uncompressed"])
            self.assertEqual(64, len(report["sha256"]))
            self.assertGreater(report["zip_and_signing_overhead_bytes"], 0)

    def test_query_configuration_and_alias_snapshot(self):
        code = (SOURCE / "SearchMainActivity.kt").read_text(encoding="utf-8")
        self.assertNotIn("postDelayed(task, 180L)", code)
        self.assertIn("SearchPerformancePolicy.queryDelayMs", code)
        self.assertIn("val aliases = sourceAliases()", code)
        self.assertIn("SearchQueryParser.parse(raw, aliases,", code)
        self.assertIn("if (loading)", code)
        load = code.split("private fun loadSettingsAndSources()", 1)[1].split("private fun loadPersonalExtras", 1)[0]
        self.assertIn("val app = applicationContext", load)
        self.assertLess(load.index("preferencesLoaded = true"), load.index("NativeRouteStore.loadAll(app)"))

    def test_stale_frame_work_cancelled(self):
        code = (SOURCE / "SearchMainActivity.kt").read_text(encoding="utf-8")
        self.assertIn("resultBinder.cancel()", code)
        self.assertIn("sourceBinder.cancel()", code)
        self.assertIn("requestGeneration != generation", code)
        self.assertIn("signal.throwIfCanceled()", code)

    def test_glass_dirty_geometry_and_hard_cap(self):
        code = (SOURCE / "SearchComponentGlass.kt").read_text(encoding="utf-8")
        self.assertIn("else if (dirty) sync()", code)
        self.assertIn("OnGlobalLayoutListener", code)
        self.assertIn("OnScrollChangedListener", code)
        self.assertIn("created >= 2", code)
        self.assertIn("layer.bounds.set(bounds)", code)
        self.assertLess(code.index("iterator.remove()"), code.index("dialog.show()"))
        self.assertIn("root.removeCallbacks(deferredSync)", code)

    def test_release_is_optimized_without_production_debug_signing(self):
        gradle = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        release = gradle.split('getByName("release") {', 1)[1].split('create("benchmark")', 1)[0]
        self.assertIn("isMinifyEnabled = true", release)
        self.assertIn("isShrinkResources = true", release)
        self.assertIn("proguard-android-optimize.txt", release)
        self.assertNotIn("signingConfig =", release)
        self.assertIn("isDebuggable = false", gradle)
        self.assertNotIn("abiFilters", gradle)


if __name__ == "__main__":
    unittest.main()
