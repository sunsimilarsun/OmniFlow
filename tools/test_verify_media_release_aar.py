"""Independent Media Release AAR boundary verification with synthetic archives."""
from __future__ import annotations

from io import BytesIO
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_media_release_aar import MediaAarRejected, verify, FQCN_PATH


class MediaAarTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def aar(self, name, classes):
        result = self.root / (name + ".aar")
        classes_buffer = BytesIO()
        with zipfile.ZipFile(classes_buffer, "w") as jar:
            for item in classes:
                jar.writestr(FQCN_PATH + item + ".class", b"\xca\xfe\xba\xbe")
        with zipfile.ZipFile(result, "w") as archive:
            archive.writestr("classes.jar", classes_buffer.getvalue())
        return result

    def fixtures(self):
        core = self.aar("core", ["ZipMediaEntrypoint", "MediaCapabilityPort"])
        media = self.aar("media", [
            "MediaZipEntry", "MediaCapabilityPortAdapter", "MediaPlayerActivity",
            "MediaDownloadsActivity", "MediaShareActivity",
            "MediaPlaybackService", "MediaDownloadService",
        ])
        return core, media

    def test_valid_boundary_does_not_claim_zip_is_installable(self):
        result = verify(*self.fixtures())
        self.assertFalse(result["mediaZipInstallable"])
        self.assertEqual(result["coreClassCount"], 2)
        self.assertEqual(result["mediaClassCount"], 7)

    def test_rejects_missing_media_engine(self):
        core, _ = self.fixtures()
        media = self.aar("media", ["MediaZipEntry", "MediaCapabilityPortAdapter"])
        with self.assertRaisesRegex(MediaAarRejected, "missing"):
            verify(core, media)

    def test_rejects_core_implementation_mixed_into_media(self):
        core, _ = self.fixtures()
        media = self.aar("media", [
            "MediaZipEntry", "MediaCapabilityPortAdapter", "MediaPlayerActivity",
            "MediaDownloadsActivity", "MediaShareActivity",
            "MediaPlaybackService", "MediaDownloadService", "ZipProbeRuntime",
        ])
        with self.assertRaisesRegex(MediaAarRejected, "Core-owned"):
            verify(core, media)

    def test_rejects_media_implementation_mixed_into_core(self):
        _, media = self.fixtures()
        core = self.aar("core", ["ZipMediaEntrypoint", "MediaCapabilityPort",
                                 "MediaPlayerActivity"])
        with self.assertRaisesRegex(MediaAarRejected, "Media-owned"):
            verify(core, media)

    def test_missing_core_abi_rejected(self):
        _, media = self.fixtures()
        core = self.aar("core", ["ZipMediaEntrypoint"])
        with self.assertRaisesRegex(MediaAarRejected, "Core ZIP ABI"):
            verify(core, media)

    def test_bad_archive_rejected(self):
        core, media = self.fixtures()
        core.write_bytes(b"invalid-zip")
        with self.assertRaises(MediaAarRejected):
            verify(core, media)


if __name__ == "__main__":
    unittest.main()
