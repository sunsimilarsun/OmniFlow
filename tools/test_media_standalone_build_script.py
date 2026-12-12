"""Exercise Windows build-script/report handling with substitute local tools, never Gradle."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
POWERSHELL = shutil.which("pwsh") or shutil.which("powershell")

DRIVER = r'''
import json, os, pathlib, sys, zipfile
role, args = sys.argv[1], sys.argv[2:]
root = pathlib.Path(os.environ["MEDIA_TEST_ROOT"])
with (root / "calls.jsonl").open("a", encoding="utf-8") as stream:
    stream.write(json.dumps({"role": role, "args": args}) + "\n")
if role == "gradle" and args == ["--version"]:
    print("Gradle 8.13")
elif role == "gradle":
    code = int(os.environ.get("MEDIA_TEST_GRADLE_EXIT", "0"))
    if code:
        sys.exit(code)
    task = next(arg.split(":")[-1] for arg in args if arg.endswith("UnitTest"))
    variant = "benchmark" if "Benchmark" in task else "debug"
    results = root / "apps/media/app/build/test-results" / task
    results.mkdir(parents=True)
    skipped = os.environ.get("MEDIA_TEST_FIXTURE_SKIPPED", "0") == "1"
    cases = [("MediaAdaptiveRobolectricTest", "selectedHlsAndDashResourcesRemainReadableWithoutUpstream"),
             ("MediaMp4ExtractorRobolectricTest", "headAndTailMetadataSupportExtractionAndOfflineSeek"),
             ("MediaAdaptiveSelectionTest", "actualHelperFreezesChosenHlsVideoAndChineseAudioAndKeepsEarlierRequestImmutable"),
             ("MediaAdaptiveSelectionTest", "actualHelperFreezesDashAudioAndVideoWithoutBroadeningToAllTracks"),
             ("MediaAdaptiveExportTest", "savedHlsAndDashBecomeCompleteMp4WithoutNetworkOrCodecs"),
             ("MediaAes128ExportTest", "savedAes128DefaultIvAndRotationBecomeCompleteMp4WithoutNetworkOrCodecs"),
             ("MediaAes128ExportTest", "missingInvalidKeysAndMissingEncryptedSegmentsNeverCompleteOfflineExport"),
             ("MediaAes128DownloadTest", "productionManagerSavesAes128ThenPreparesAndExportsItsPrivateCacheWithoutHttp"),
             ("MediaAutoCacheTest", "sharedCacheCompletesAfterForegroundSourceClosesAndDuplicateStartDoesNotRedownload"),
             ("MediaAutoCacheTest", "partiallyPlayedHlsSegmentWithoutRangeResumesOnlyWithUnchangedStrongValidator"),
             ("MediaAutoCacheTest", "lowSpaceDoesNotPreventImmediateCompatibleStreaming"),
             ("MediaUnifiedPlaybackCacheTest", "actualPlayingStartsCompleteCacheAndControllerPauseStillReachesCompletion")]
    for cls, name in cases:
        body = "<skipped/>" if skipped else ""
        qualified = ("dev.omniflow.media." if cls == "MediaUnifiedPlaybackCacheTest" else "dev.omniflow.omniflow.") + cls
        (results / ("TEST-" + cls + "-" + name + ".xml")).write_text(
            '<testsuite name="' + qualified + '" tests="1" failures="0" errors="0" skipped="' + str(int(skipped)) + '">'
            '<testcase classname="' + qualified + '" name="' + name + '">' + body +
            '</testcase></testsuite>', encoding="utf-8")
    apk = root / "apps/media/app/build/outputs/apk" / variant / ("app-" + variant + ".apk")
    apk.parent.mkdir(parents=True)
    # A real ZIP exercises the production archive reader; contents and tool
    # signatures are deliberately synthetic and cannot be installed as an APK.
    with zipfile.ZipFile(apk, "w") as archive:
        archive.writestr("AndroidManifest.xml", "synthetic build-script fixture")
        archive.writestr("classes.dex", b"synthetic dex")
        archive.writestr("lib/arm64-v8a/libfixture.so", b"synthetic native library")
elif role == "apksigner":
    if os.environ.get("MEDIA_TEST_SIGNATURE_OK") != "1":
        sys.exit(31)
    print("Verifies")
    print("Verified using v2 scheme (APK Signature Scheme v2): true")
    print("Signer #1 certificate SHA-256 digest: " + "a" * 64)
elif role == "git" and "rev-parse" in args:
    print("1" * 40)
'''


@unittest.skipUnless(os.name == "nt" and POWERSHELL, "Windows PowerShell build script")
class MediaStandaloneBuildScriptTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="media build script ")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / "scripts").mkdir()
        (self.root / "apps/media").mkdir(parents=True)
        shutil.copyfile(ROOT / "scripts/build_media_standalone.ps1",
                        self.root / "scripts/build_media_standalone.ps1")
        self.output = self.root / "evidence"
        self.output.mkdir()
        self.old_report = {"sha256": "previous-success", "variant": "debug"}
        (self.output / "apk-report.json").write_text(json.dumps(self.old_report), encoding="utf-8")
        self.driver = self.root / "driver.py"
        self.driver.write_text(DRIVER, encoding="utf-8")
        self.gradle = self.make_tool(self.root / "gradle.bat", "gradle")
        self.python = self.make_tool(self.root / "python.bat", "python")
        self.sdk = self.root / "sdk"
        self.make_tool(self.sdk / "build-tools/36.0.0/apksigner.bat", "apksigner")
        self.env = dict(os.environ, MEDIA_TEST_ROOT=str(self.root), ANDROID_SDK_ROOT=str(self.sdk))

    def make_tool(self, path, role):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('@echo off\n"' + sys.executable + '" "' + str(self.driver) +
                        '" ' + role + ' %*\nexit /b %errorlevel%\n', encoding="utf-8")
        return path

    def run_script(self, variant="benchmark", fixture=False, success=False):
        command = [POWERSHELL, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                   str(self.root / "scripts/build_media_standalone.ps1"), "-Variant", variant,
                   "-Gradle", str(self.gradle), "-Python", str(self.python), "-Output", str(self.output)]
        if fixture:
            command += ["-FixtureBaseUrl", "http://127.0.0.1:8765"]
        result = subprocess.run(command, env=self.env, capture_output=True, text=True, encoding="utf-8",
                                errors="replace", timeout=45)
        self.assertEqual((self.output / "apk-report.json").exists(), success, result.stdout + result.stderr)
        previous = list(self.output.glob("apk-report.previous-*.json"))
        self.assertEqual(len(previous), 1)
        self.assertEqual(json.loads(previous[0].read_text(encoding="utf-8")), self.old_report)
        return result

    def calls(self):
        path = self.root / "calls.jsonl"
        return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()] if path.exists() else []

    def test_prerequisite_failure_invalidates_previous_success(self):
        self.env["ANDROID_SDK_ROOT"] = str(self.root / "missing-sdk")
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn("Set ANDROID_SDK_ROOT", result.stderr)
        self.assertEqual(self.calls(), [])

    def test_benchmark_runs_matching_tests_and_preserves_native_exit_code(self):
        self.env["MEDIA_TEST_GRADLE_EXIT"] = "23"
        result = self.run_script()
        self.assertEqual(result.returncode, 23, result.stdout + result.stderr)
        build = next(call for call in self.calls() if call["role"] == "gradle" and call["args"] != ["--version"])
        self.assertIn(":app:testBenchmarkUnitTest", build["args"])
        self.assertNotIn(":app:testDebugUnitTest", build["args"])

    def test_requested_fixture_cannot_report_skipped_cases_as_coverage(self):
        self.env["MEDIA_TEST_FIXTURE_SKIPPED"] = "1"
        result = self.run_script(fixture=True)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("HTTP integration tests did not all pass", result.stderr)
        self.assertFalse(any(call["role"] == "apksigner" for call in self.calls()))

    def test_optional_fixture_skips_are_allowed_but_signature_failure_is_not(self):
        self.env["MEDIA_TEST_FIXTURE_SKIPPED"] = "1"
        result = self.run_script(variant="debug")
        self.assertEqual(result.returncode, 31, result.stdout + result.stderr)
        build = next(call for call in self.calls() if call["role"] == "gradle" and call["args"] != ["--version"])
        self.assertIn(":app:testDebugUnitTest", build["args"])
        self.assertEqual(len(list(self.output.glob("unit-tests-debug-*/TEST-*.xml"))), 12)

    def test_success_report_reads_named_junit_suites_and_verified_artifact_metadata(self):
        # aapt has an .exe path in the real script. Compile a tiny local stand-in
        # with the Windows .NET Framework compiler instead of changing that path
        # or rewriting the script under test. No Android build tools are invoked.
        framework = Path(os.environ.get("WINDIR", r"C:\Windows")) / "Microsoft.NET"
        compiler = next((framework / architecture / "v4.0.30319/csc.exe"
                         for architecture in ("Framework64", "Framework")
                         if (framework / architecture / "v4.0.30319/csc.exe").is_file()), None)
        if compiler is None:
            self.skipTest("Windows .NET Framework C# compiler required for the aapt.exe stand-in")
        source = self.root / "AaptFixture.cs"
        source.write_text('''using System;
static class AaptFixture {
    static int Main(string[] args) {
        if (args.Length != 3 || args[0] != "dump" || args[1] != "badging") return 32;
        Console.WriteLine("package: name='dev.omniflow.media' versionCode='2' versionName='0.1.1-dev' platformBuildVersionName='16' platformBuildVersionCode='36'");
        Console.WriteLine("sdkVersion:'24'");
        Console.WriteLine("targetSdkVersion:'36'");
        Console.WriteLine("native-code: 'arm64-v8a'");
        return 0;
    }
}
''', encoding="utf-8")
        executable = self.sdk / "build-tools/36.0.0/aapt.exe"
        compiled = subprocess.run([str(compiler), "/nologo", "/target:exe", "/out:" + str(executable),
                                   str(source)], capture_output=True, text=True, timeout=45)
        self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
        git_directory = self.root / "fake-tools"
        self.make_tool(git_directory / "git.bat", "git")
        self.env["PATH"] = str(git_directory) + os.pathsep + self.env["PATH"]
        self.env["MEDIA_TEST_SIGNATURE_OK"] = "1"

        result = self.run_script(fixture=True, success=True)

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        report = json.loads((self.output / "apk-report.json").read_text(encoding="utf-8-sig"))
        self.assertEqual(report["package"], "dev.omniflow.media")
        self.assertEqual(report["versionName"], "0.1.1-dev")
        self.assertEqual(report["versionCode"], 2)
        self.assertEqual(report["variant"], "benchmark")
        apk = self.root / "apps/media/app/build/outputs/apk/benchmark/app-benchmark.apk"
        self.assertEqual(Path(report["path"]), apk)
        self.assertEqual(report["bytes"], apk.stat().st_size)
        self.assertEqual(report["sha256"], hashlib.sha256(apk.read_bytes()).hexdigest())
        self.assertEqual(report["sourceCommit"], "1" * 40)
        self.assertFalse(report["hasUncommittedMediaChanges"])
        self.assertEqual(report["unitTests"]["task"], ":app:testBenchmarkUnitTest")
        self.assertEqual(report["unitTests"]["counts"], {"tests": 12, "failures": 0, "errors": 0, "skipped": 0})
        self.assertEqual(len(list(Path(report["unitTests"]["evidence"]).glob("TEST-*.xml"))), 12)
        self.assertTrue(report["adaptiveNetworkFixtureEnabled"])
        self.assertEqual([case["status"] for case in report["networkFixtureCoverage"]], ["passed"] * 12)
        self.assertIn("Signer #1 certificate SHA-256 digest: " + "a" * 64,
                      (self.output / "signature.txt").read_text(encoding="utf-8-sig"))
        self.assertIn("versionName='0.1.1-dev'",
                      (self.output / "apk-badging.txt").read_text(encoding="utf-8-sig"))


if __name__ == "__main__":
    unittest.main()
