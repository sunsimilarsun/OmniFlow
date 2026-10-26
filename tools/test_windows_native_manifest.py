"""Run the real Windows manifest bootstrap without Flutter or an Android SDK."""
from copy import deepcopy
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET

from test_browser_manifest_patch import ANDROID, FIXTURE


ROOT = Path(__file__).resolve().parents[1]
PYTHON_PATCH = ROOT / "scripts/patch_android_manifest.py"
BOOTSTRAP = ROOT / "scripts/bootstrap.ps1"
SCHEDULER = (
    "androidx.media3.exoplayer.scheduler."
    "PlatformScheduler$PlatformSchedulerService"
)
BOOT_PERMISSION = "android.permission.RECEIVE_BOOT_COMPLETED"
VIEW_ACTION = "android.intent.action.VIEW"
NATIVE_ACTIVITIES = {
    ".MainActivity", ".RouterEntryActivity", ".OmniHomeActivity",
    ".BrowserActivity", ".MediaPlayerActivity", ".MediaDownloadsActivity",
    ".BrowserSubscriptionsActivity",
}

ET.register_namespace("android", ANDROID[1:-1])


def _canonical(element):
    """Compare XML meaning without whitespace, prefixes or declaration order."""
    return (
        element.tag,
        tuple(sorted(element.attrib.items())),
        (element.text or "").strip(),
        tuple(sorted(_canonical(child) for child in element)),
    )


def _native_contract(text):
    """The shared host patch owns native entries, HTTP policy and boot recovery.

    Windows also installs contacts permissions and AccessibilityService in its
    earlier bootstrap prelude; those are outside the Python native-host patch.
    """
    root = ET.fromstring(text)
    app = root.find("application")
    return {
        "cleartext": app.get(ANDROID + "usesCleartextTraffic"),
        "activities": sorted(
            _canonical(node) for node in app.findall("activity")
            if node.get(ANDROID + "name") in NATIVE_ACTIVITIES
        ),
        "services": sorted(
            _canonical(node) for node in app.findall("service")
            if node.get(ANDROID + "name") in {SCHEDULER, ".MediaDownloadService"}
        ),
        "boot_permissions": [
            _canonical(node) for node in root.findall("uses-permission")
            if node.get(ANDROID + "name") == BOOT_PERMISSION
        ],
    }


def _fixture():
    # The host split runs after Flutter's NormalTheme metadata is installed.
    # Keep a Unicode value to exercise Windows PowerShell 5.1 UTF-8 decoding.
    return FIXTURE.replace('android:label="OmniFlow"',
                           'android:label="OmniFlow 测试"').replace(
        "</activity>",
        '<meta-data android:name="io.flutter.embedding.android.NormalTheme" '
        'android:resource="@style/OmniFlowGlassTheme" /></activity>',
        1,
    )


class WindowsNativeManifestTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.powershell = shutil.which("powershell.exe")
        if cls.powershell is None:
            if os.name == "nt":
                raise RuntimeError("Windows must execute these tests with powershell.exe")
            raise unittest.SkipTest("Windows PowerShell is unavailable on this platform")

        source = BOOTSTRAP.read_text(encoding="utf-8-sig")
        start = source.index("$manifest = Join-Path $main 'AndroidManifest.xml'")
        end_marker = (
            "[System.IO.File]::WriteAllText($manifest, $hostManifest.OuterXml, "
            "[System.Text.UTF8Encoding]::new($false))"
        )
        end = source.index(end_marker, start) + len(end_marker)
        # Execute the actual read/migrate/write code, not a copied test version.
        cls.manifest_fragment = source[start:end]

    def _run_windows(self, manifest):
        runner = manifest.parent / "native-manifest-bootstrap.ps1"
        runner.write_text(
            "param([Parameter(Mandatory=$true)][string]$MainDirectory)\n"
            "$ErrorActionPreference = 'Stop'\n"
            "[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)\n"
            "$main = $MainDirectory\n" + self.manifest_fragment + "\n",
            encoding="utf-8-sig",
        )
        return subprocess.run(
            [self.powershell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy",
             "Bypass", "-File", str(runner), "-MainDirectory", str(manifest.parent)],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=30,
        )

    def _run_python(self, manifest):
        return subprocess.run(
            [sys.executable, str(PYTHON_PATCH), str(manifest)],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=30,
        )

    def _python_host(self, directory):
        manifest = directory / "AndroidManifest.xml"
        manifest.write_text(_fixture(), encoding="utf-8")
        result = self._run_python(manifest)
        self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
        return manifest

    @staticmethod
    def _router(root):
        return next(node for node in root.find("application").findall("activity")
                    if node.get(ANDROID + "name") == ".RouterEntryActivity")

    @staticmethod
    def _view_filters(router):
        return [node for node in router.findall("intent-filter")
                if any(action.get(ANDROID + "name") == VIEW_ACTION
                       for action in node.findall("action"))]

    @staticmethod
    def _scheduler(root):
        return next(node for node in root.find("application").findall("service")
                    if node.get(ANDROID + "name") == SCHEDULER)

    @staticmethod
    def _write_tree(manifest, root):
        manifest.write_text(ET.tostring(root, encoding="unicode"), encoding="utf-8")

    def _assert_complete(self, manifest):
        raw = manifest.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"))
        root = ET.fromstring(raw)
        app = root.find("application")
        self.assertEqual(app.get(ANDROID + "label"), "OmniFlow 测试")
        filters = self._view_filters(self._router(root))
        self.assertEqual(len(filters), 1)
        self.assertEqual({node.get(ANDROID + "scheme")
                          for node in filters[0].findall("data")}, {"http", "https"})
        self.assertEqual({node.get(ANDROID + "name")
                          for node in filters[0].findall("category")},
                         {"android.intent.category.DEFAULT",
                          "android.intent.category.BROWSABLE"})
        schedulers = [node for node in app.findall("service")
                      if node.get(ANDROID + "name") == SCHEDULER]
        self.assertEqual(len(schedulers), 1)
        self.assertEqual(schedulers[0].get(ANDROID + "permission"),
                         "android.permission.BIND_JOB_SERVICE")
        self.assertEqual(schedulers[0].get(ANDROID + "exported"), "true")
        self.assertEqual(sum(node.get(ANDROID + "name") == BOOT_PERMISSION
                             for node in root.findall("uses-permission")), 1)
        return _native_contract(raw)

    def test_fresh_host_matches_python_and_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            expected = self._python_host(directory).read_text(encoding="utf-8")
            manifest = directory / "AndroidManifest.xml"
            manifest.write_text(_fixture(), encoding="utf-8")
            result = self._run_windows(manifest)
            self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
            self.assertEqual(self._assert_complete(manifest), _native_contract(expected))
            first = manifest.read_bytes()
            again = self._run_windows(manifest)
            self.assertEqual(again.returncode, 0, again.stderr or again.stdout)
            self.assertEqual(manifest.read_bytes(), first)

    def test_legacy_host_migrates_view_scheduler_and_boot_permission(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            manifest = self._python_host(directory)
            root = ET.fromstring(manifest.read_text(encoding="utf-8"))
            router = self._router(root)
            for node in self._view_filters(router):
                router.remove(node)
            root.find("application").remove(self._scheduler(root))
            for node in root.findall("uses-permission"):
                if node.get(ANDROID + "name") == BOOT_PERMISSION:
                    root.remove(node)
            self._write_tree(manifest, root)
            legacy = manifest.read_bytes()
            expected_result = self._run_python(manifest)
            self.assertEqual(expected_result.returncode, 0,
                             expected_result.stderr or expected_result.stdout)
            expected = manifest.read_text(encoding="utf-8")
            manifest.write_bytes(legacy)
            result = self._run_windows(manifest)
            self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
            self.assertEqual(self._assert_complete(manifest), _native_contract(expected))
            first = manifest.read_bytes()
            again = self._run_windows(manifest)
            self.assertEqual(again.returncode, 0, again.stderr or again.stdout)
            self.assertEqual(manifest.read_bytes(), first)

    def _assert_rejected(self, mutate, message, python_also_rejects=False):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = self._python_host(Path(tmp))
            root = ET.fromstring(manifest.read_text(encoding="utf-8"))
            mutate(root)
            self._write_tree(manifest, root)
            original = manifest.read_bytes()
            if python_also_rejects:
                result = self._run_python(manifest)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(manifest.read_bytes(), original)
            result = self._run_windows(manifest)
            self.assertNotEqual(result.returncode, 0, "Unsafe host was accepted")
            self.assertIn(message, result.stdout + result.stderr)
            self.assertEqual(manifest.read_bytes(), original,
                             "A rejected migration must preserve the original manifest")

    def test_incomplete_view_filter_is_rejected_without_writing(self):
        for tag, attribute, value in (
            ("category", "name", "android.intent.category.DEFAULT"),
            ("category", "name", "android.intent.category.BROWSABLE"),
            ("data", "scheme", "http"),
            ("data", "scheme", "https"),
        ):
            with self.subTest(missing=value):
                def mutate(root):
                    view = self._view_filters(self._router(root))[0]
                    view.remove(next(node for node in view.findall(tag)
                                     if node.get(ANDROID + attribute) == value))
                self._assert_rejected(mutate, "Router VIEW filter", True)

    def test_extra_view_scheme_is_rejected_without_writing(self):
        def mutate(root):
            view = self._view_filters(self._router(root))[0]
            ET.SubElement(view, "data", {ANDROID + "scheme": "file"})
        self._assert_rejected(mutate, "Router VIEW filter")

    def test_duplicate_view_filter_is_rejected_without_writing(self):
        def mutate(root):
            router = self._router(root)
            router.append(deepcopy(self._view_filters(router)[0]))
        self._assert_rejected(mutate, "Router VIEW filter", True)

    def test_unsafe_scheduler_is_rejected_without_writing(self):
        for attribute, value in (
            ("permission", None),
            ("permission", "android.permission.INTERNET"),
            ("exported", "false"),
        ):
            with self.subTest(attribute=attribute, value=value):
                def mutate(root):
                    scheduler = self._scheduler(root)
                    if value is None:
                        scheduler.attrib.pop(ANDROID + attribute)
                    else:
                        scheduler.set(ANDROID + attribute, value)
                self._assert_rejected(mutate, "Unsafe PlatformSchedulerService",
                                      python_also_rejects=attribute == "permission")

    def test_duplicate_scheduler_is_rejected_without_writing(self):
        def mutate(root):
            root.find("application").append(deepcopy(self._scheduler(root)))
        self._assert_rejected(mutate, "Unsafe PlatformSchedulerService")

    def test_duplicate_router_is_rejected_without_writing(self):
        def mutate(root):
            root.find("application").append(deepcopy(self._router(root)))
        self._assert_rejected(mutate, "RouterEntryActivity", True)

    def test_legacy_router_without_launcher_is_rejected_without_writing(self):
        def mutate(root):
            router = self._router(root)
            for node in router.findall("intent-filter"):
                actions = {action.get(ANDROID + "name")
                           for action in node.findall("action")}
                if VIEW_ACTION in actions or "android.intent.action.MAIN" in actions:
                    router.remove(node)
        self._assert_rejected(mutate, "RouterEntryActivity", True)


if __name__ == "__main__":
    unittest.main()
