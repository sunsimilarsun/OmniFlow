"""R2 host Gradle retirement tests; no Android SDK required."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location(
    "retire_content_room_host", ROOT / "scripts/retire_content_room_host.py",
)
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


class RoomRetirementTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.host = Path(self.temp.name)
        self.gradle = self.host / "app/build.gradle.kts"
        self.gradle.parent.mkdir(parents=True)

    def write(self, body):
        self.gradle.write_text(body, encoding="utf-8")

    def test_fresh_host_unmodified(self):
        source = 'plugins { id("kotlin-android") }\n'
        self.write(source)
        self.assertFalse(module.apply(self.host))
        self.assertEqual(source, self.gradle.read_text(encoding="utf-8"))

    def test_legacy_owned_block_removed_without_touching_media_or_junit(self):
        src = ('plugins {\n    id("kotlin-android")\n'
               '    id("kotlin-kapt") ' + module.MARK + '\n}\n'
               'dependencies { implementation("androidx.media3:media3-exoplayer:1.9.4") }\n'
               + module.START + '\n' + module.KOTLIN_BLOCK + '\n'
               + module.END + '\n')
        self.write(src)
        self.assertTrue(module.apply(self.host))
        text = self.gradle.read_text(encoding="utf-8")
        self.assertIn("androidx.media3:media3-exoplayer", text)
        self.assertNotIn("androidx.room", text)
        self.assertNotIn("kotlin-kapt", text)
        self.assertTrue(module.inspect(self.host)[1] == module.inspect(self.host)[2])
        self.assertFalse(module.apply(self.host))

    def test_modified_room_block_is_never_destroyed(self):
        self.write('plugins {\n    id("kotlin-kapt") ' + module.MARK + '\n}\n'
                   + module.START + '\n'
                   + module.KOTLIN_BLOCK.replace("2.6.1", "2.8.4") + '\n'
                   + module.END + '\n')
        before = self.gradle.read_bytes()
        with self.assertRaises(module.Refused):
            module.apply(self.host)
        self.assertEqual(before, self.gradle.read_bytes())

    def test_unowned_kapt_room_is_rejected(self):
        for bad in ('implementation("androidx.room:room-runtime:2.6.1")',
                    'id("kotlin-kapt")', 'arg("room.schemaLocation", "other")'):
            self.write('plugins {\n' + bad + '\n}\n')
            with self.subTest(bad=bad), self.assertRaises(module.Refused):
                module.apply(self.host)

    def test_malformed_file_is_preserved(self):
        self.write(module.START + '\n' + module.KOTLIN_BLOCK + '\n')
        with self.assertRaises(module.Refused):
            module.apply(self.host)

    def test_linked_file_is_preserved(self):
        try:
            self.gradle.symlink_to(self.host / "outside")
        except OSError as error:
            if getattr(error, "winerror", None) == 1314:
                self.skipTest("Windows account cannot create symbolic links")
            raise
        with self.assertRaises(module.Refused):
            module.apply(self.host)


if __name__ == "__main__":
    unittest.main()
