"""Warning-policy preservation around the real R8 execution path."""
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import zipfile

from shrink_media_zip import exact_warning_inputs, member_preservation, shrink


class ShrinkMediaZipTests(unittest.TestCase):
    def test_only_synthetic_flagged_lambda_bridges_may_change(self):
        owner = "Landroidx/media3/Example;"
        old, new = (owner, "lambda$callback$0", "()V"), (owner, "$r8$lambda$hash", "()V")
        result = member_preservation({old: 0x1008}, {new: 0x1008}, set(), set(), {owner})
        self.assertEqual([], result["missingMethods"])
        self.assertEqual(1, len(result["compilerSyntheticMethodChanges"]["removedD8"]))
        with self.assertRaisesRegex(ValueError, "protected"):
            member_preservation({old: 0x0008}, {new: 0x1008}, set(), set(), {owner})
        normal = (owner, "play", "()V")
        with self.assertRaisesRegex(ValueError, "protected"):
            member_preservation({normal: 0x1008}, {}, set(), set(), {owner})

    def test_no_protected_field_may_be_lost(self):
        owner = "Landroidx/media3/Example;"
        with self.assertRaisesRegex(ValueError, "protected"):
            member_preservation({}, {}, {(owner, "state", "I")}, set(), {owner})

    def test_upstream_keep_rules_and_class_bytes_survive_exact_warning_policy(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "library.jar"
            with zipfile.ZipFile(source, "w") as jar:
                jar.writestr("Example.class", b"unchanged bytecode")
                jar.writestr("META-INF/proguard/library.pro", "-dontwarn unknown.**\n-keepnames class Example\n")
            paths, removed = exact_warning_inputs([source], root / "filtered")
            with zipfile.ZipFile(paths[0]) as jar:
                self.assertEqual(b"unchanged bytecode", jar.read("Example.class"))
                config = jar.read("META-INF/proguard/library.pro").decode()
                self.assertIn("-keepnames class Example", config)
                self.assertNotIn("-dontwarn", config)
            self.assertEqual("-dontwarn unknown.**", removed[0]["rule"])
            with zipfile.ZipFile(source) as original:
                self.assertIn(b"-dontwarn", original.read("META-INF/proguard/library.pro"))

    def test_multiline_upstream_suppression_fails_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "library.jar"
            with zipfile.ZipFile(source, "w") as jar:
                jar.writestr("META-INF/proguard/library.pro", "-dontwarn \\\nunknown.**\n")
            with self.assertRaisesRegex(ValueError, "Multiline"):
                exact_warning_inputs([source], root / "filtered")

    def test_invalid_optional_bytecode_proof_prevents_compiler_execution(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with (mock.patch("shrink_media_zip.load_optional_proof", return_value=({}, {}, ["Evidence hash mismatch"])),
                  mock.patch("shrink_media_zip.subprocess.run") as compiler):
                with self.assertRaisesRegex(ValueError, "proof missing"):
                    shrink(root, [], root, root, root, root, root, root, [root], root, {})
                compiler.assert_not_called()


if __name__ == "__main__":
    unittest.main()
