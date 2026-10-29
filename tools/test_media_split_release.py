"""Media split release evidence, including cross-version, signers and identity."""
import sys
import tempfile
from pathlib import Path
from unittest import TestCase, main, mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import browser_split_release as common
import media_split_release as media


class MediaSplitReleaseTest(TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.base, self.split = self.root/"base.apk", self.root/"media.apk"
        for path in (self.base, self.split):
            with zipfile.ZipFile(path, "w") as apk:
                apk.writestr("AndroidManifest.xml", b"fixture only")
        self.cert = "c"*64

    def response(self, command):
        if command[1:3] == ["dump", "badging"]:
            name = command[-1]
            split = " split='media'" if name == str(self.split) else ""
            return f"package: name='dev.omniflow.omniflow' versionCode='17'{split}\n"
        return f"Signer #1 certificate SHA-256 digest: {self.cert}\n"

    def test_media_signed_identity_matches_core(self):
        with mock.patch.object(common, "run_tool", self.response):
            offer = common.create_offer(self.base, self.split,
                module_id="media", split_name="media")
        self.assertEqual(offer["moduleId"], "media")
        self.assertEqual(offer["splitName"], "media")
        self.assertEqual(offer["versionCode"], 17)
        self.assertFalse(offer["trustedNetworkIndex"])
        self.assertEqual(offer["signerSha256"], [self.cert])

    def test_prevents_media_base_only_or_wrong_id(self):
        def wrong(command):
            return self.response(command).replace("split='media'", "split='browser'")
        with mock.patch.object(common, "run_tool", wrong):
            with self.assertRaises(common.Refused):
                common.create_offer(self.base, self.split, module_id="media",
                                    split_name="media")
        with mock.patch.object(common, "run_tool", self.response):
            with self.assertRaises(common.Refused):
                common.create_offer(self.base, self.split, module_id="media",
                                    split_name="browser")

    def test_rejects_mismatched_signing_keys(self):
        def wrong(command):
            value = self.response(command)
            if command[1] == "verify" and command[-1] == str(self.split):
                return value.replace(self.cert, "e"*64)
            return value
        with mock.patch.object(common, "run_tool", wrong):
            with self.assertRaises(common.Refused):
                common.create_offer(self.base, self.split, module_id="media",
                                    split_name="media")

    def test_rejects_mismatched_version(self):
        def wrong(command):
            value = self.response(command)
            if command[1] == "dump" and command[-1] == str(self.split):
                return value.replace("versionCode='17'", "versionCode='18'")
            return value
        with mock.patch.object(common, "run_tool", wrong):
            with self.assertRaises(common.Refused):
                common.create_offer(self.base, self.split, module_id="media",
                                    split_name="media")

    def test_unverified_archive_is_refused(self):
        self.split.write_bytes(b"not-apk")
        with mock.patch.object(common, "run_tool", self.response):
            with self.assertRaises(common.Refused):
                common.create_offer(self.base, self.split, module_id="media",
                                    split_name="media")


if __name__ == "__main__":
    main()
