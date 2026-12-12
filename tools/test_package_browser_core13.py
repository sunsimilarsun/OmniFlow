"""Offline Browser ZIP contract tests; a synthetic DEX is not a build substitute."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from package_browser_zip import package


class BrowserCore13PackageTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.dependencies = self.root / "deps"
        self.dependencies.mkdir()
        self.feature = self.root / "feature.aar"
        self.core = self.root / "core.aar"
        for path in (self.feature, self.core):
            with zipfile.ZipFile(path, "w") as aar:
                aar.writestr("classes.jar", b"synthetic-classes")
        self.jar(self.dependencies / "okhttp-4.jar", {
            "okhttp3/internal/publicsuffix/publicsuffixes.gz": b"publicsuffix"
        })
        self.jar(self.dependencies / "okio-3.jar", {"README": b"okio"})

    @staticmethod
    def jar(path: Path, files: dict[str, bytes]):
        with zipfile.ZipFile(path, "w") as archive:
            for name, data in files.items():
                archive.writestr(name, data)

    def invoke(self, *, classes=None, version=2):
        output = self.root / "OmniFlow-Browser.zip"
        if classes is None:
            classes = {
                "Ldev/omniflow/omniflow/BrowserZipEntry;",
                "Ldev/omniflow/omniflow/BrowserScreen;",
                "Ldev/omniflow/omniflow/BrowserSubscriptionsScreen;",
            }

        def synthetic_d8(args, **kwargs):
            self.assertIn("--classpath", args)
            self.assertIn("--min-api", args)
            dex = Path(args[args.index("--output") + 1]) / "classes.dex"
            dex.write_bytes(b"dex\n035\x00" + bytes(32))

        with (patch("package_browser_zip.subprocess.run", side_effect=synthetic_d8),
              patch("package_browser_zip.dex_class_definitions", return_value=classes)):
            package(self.feature, self.core, self.dependencies,
                    self.root / "android.jar", self.root / "d8.jar", output, version)
        return output

    def test_new_browser_zip_requires_fixed_core15_and_keeps_private_http_resource(self):
        output = self.invoke()
        with zipfile.ZipFile(output) as bundle:
            manifest = json.loads(bundle.read("module.json"))
            self.assertEqual(manifest["schemaVersion"], 1)
            self.assertEqual(manifest["id"], "browser")
            self.assertEqual(manifest["entryClass"], "dev.omniflow.omniflow.BrowserZipEntry")
            self.assertEqual(manifest["minCoreVersionCode"], 15)
            self.assertEqual(manifest["versionCode"], 2)
            self.assertIn("okhttp3/internal/publicsuffix/publicsuffixes.gz",
                          bundle.namelist())

    def test_missing_private_http_runtime_is_rejected(self):
        (self.dependencies / "okio-3.jar").unlink()
        with self.assertRaisesRegex(ValueError, "Browser HTTP dependencies missing"):
            self.invoke()

    def test_core_host_must_not_ship_inside_browser_dex(self):
        classes = {
            "Ldev/omniflow/omniflow/BrowserZipEntry;",
            "Ldev/omniflow/omniflow/BrowserScreen;",
            "Ldev/omniflow/omniflow/BrowserSubscriptionsScreen;",
            "Ldev/omniflow/omniflow/BrowserHostActivity;",
        }
        with self.assertRaises(AssertionError):
            self.invoke(classes=classes)


if __name__ == "__main__":
    unittest.main()
