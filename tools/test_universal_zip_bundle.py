"""Universal signed ZIP envelope tests. Does not install or execute plugin code."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from zip_probe_bundle import (
    build, BundleRejected, ENTRY_CLASSES, GENERIC_MODULES, SYSTEM_MODULES
)


DEX_FIXTURE = b"dex\n035\x00" + bytes(112)


class UniversalZipBundleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name)
        self.dex = self.folder / "classes.dex"
        self.dex.write_bytes(DEX_FIXTURE)

    def test_every_module_has_a_fixed_entry_and_core_12_gate(self):
        for module in sorted(GENERIC_MODULES | SYSTEM_MODULES):
            with self.subTest(module=module):
                output = self.folder / f"{module}.zip"
                record = build(self.dex, output, version=1, min_core=12,
                               module=module)
                self.assertTrue(record["unsigned"])
                with zipfile.ZipFile(output) as jar:
                    manifest = json.loads(jar.read("module.json"))
                    self.assertEqual(manifest["id"], module)
                    self.assertEqual(manifest["entryClass"], ENTRY_CLASSES[module])
                    self.assertEqual(manifest["minCoreVersionCode"], 12)
                with self.assertRaises(BundleRejected):
                    build(self.dex, self.folder / f"{module}-old.zip",
                          version=1, min_core=11, module=module)

    def test_unknown_module_never_supplies_arbitrary_entry(self):
        with self.assertRaises(BundleRejected):
            build(self.dex, self.folder / "invalid.zip", version=1, min_core=12,
                  module="random")
        with self.assertRaises(BundleRejected):
            build(self.dex, self.folder / "invalid.zip", version=1, min_core=12,
                  module="system")

    def test_signed_resource_paths_are_bounded_before_bundle(self):
        output = self.folder / "resource.zip"
        build(self.dex, output, version=1, min_core=12, module="notes",
              resources={"assets/icon/logo.webp": b"image"})
        with zipfile.ZipFile(output) as jar:
            self.assertEqual(jar.read("assets/icon/logo.webp"), b"image")
        for name in ("assets/../path", "assets/./path", "../escape",
                     "/root/file", "assets/space name", "assets/.hidden"):
            with self.subTest(name=name):
                with self.assertRaises(BundleRejected):
                    build(self.dex, self.folder / "bad.zip", version=1,
                          min_core=12, module="notes", resources={name: b"x"})
        with self.assertRaises(BundleRejected):
            build(self.dex, self.folder / "large.zip", version=1, min_core=12,
                  module="rss", resources={"assets/huge.png": bytes(4 * 1024 * 1024 + 1)})

    def test_diagnostic_zip_cannot_embed_assets(self):
        with self.assertRaises(BundleRejected):
            build(self.dex, self.folder / "z1.zip", version=1, min_core=9,
                  module="z1_probe", resources={"assets/x.txt": b"x"})


if __name__ == "__main__":
    unittest.main()
