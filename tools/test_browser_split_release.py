import sys
import tempfile
from pathlib import Path
from unittest import TestCase, main, mock
import zipfile
sys.path.insert(0, str(Path(__file__).resolve().parent))
import browser_split_release as m


class DistributionTest(TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.base = root / 'base.apk'
        self.split = root / 'browser.apk'
        for path in (self.base, self.split):
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr('AndroidManifest.xml', b'binary')
        self.cert = 'b' * 64

    def mock_tool(self, args):
        if args[1:3] == ['dump', 'badging']:
            name = args[-1]
            split = " split='browser'" if name == str(self.split) else ''
            return f"package: name='dev.omniflow.omniflow' versionCode='9'{split}\n"
        return f"Signer #1 certificate SHA-256 digest: {self.cert}\n"

    def test_good_local_and_network_share_identity(self):
        with mock.patch.object(m, 'run_tool', self.mock_tool):
            a = m.create_offer(self.base, self.split)
            b = m.create_offer(self.base, self.split, url='https://github.com/sunsimilarsun/OmniFlow/releases/download/v1/browser.apk')
        self.assertEqual(a['moduleId'], 'browser')
        self.assertEqual(a['versionCode'], 9)
        self.assertEqual(a['sha256'], b['sha256'])
        self.assertEqual(a['sizeBytes'], b['sizeBytes'])
        self.assertEqual(b['trustedNetworkIndex'], False)
        self.assertEqual(b['source'], 'network')

    def test_wrong_version_refused(self):
        def bad(args):
            value = self.mock_tool(args)
            return value.replace("versionCode='9'", "versionCode='10'") if args[-1] == str(self.split) else value
        with mock.patch.object(m, 'run_tool', bad):
            with self.assertRaises(m.Refused):
                m.create_offer(self.base, self.split)

    def test_wrong_signature_refused(self):
        def bad(args):
            value = self.mock_tool(args)
            if args[1] == 'verify' and args[-1] == str(self.split):
                return value.replace(self.cert, 'c' * 64)
            return value
        with mock.patch.object(m, 'run_tool', bad):
            with self.assertRaises(m.Refused):
                m.create_offer(self.base, self.split)

    def test_wrong_split_name_refused(self):
        def bad(args):
            return self.mock_tool(args).replace("split='browser'", "split='media'")
        with mock.patch.object(m, 'run_tool', bad):
            with self.assertRaises(m.Refused):
                m.create_offer(self.base, self.split)

    def test_wrong_package_refused(self):
        def bad(args):
            value = self.mock_tool(args)
            return value.replace("dev.omniflow.omniflow", "example.other") if args[-1] == str(self.split) else value
        with mock.patch.object(m, 'run_tool', bad):
            with self.assertRaises(m.Refused):
                m.create_offer(self.base, self.split)

    def test_changed_during_external_verification_refused(self):
        def changing(args):
            result = self.mock_tool(args)
            if args[1] == 'verify' and args[-1] == str(self.split):
                with zipfile.ZipFile(self.split, 'a') as archive:
                    archive.writestr('changed.bin', b'changed')
            return result
        with mock.patch.object(m, 'run_tool', changing):
            with self.assertRaises(m.Refused):
                m.create_offer(self.base, self.split)

    def test_corrupt_archive_refused(self):
        self.split.write_bytes(b'garbage')
        with self.assertRaises(m.Refused):
            m.create_offer(self.base, self.split)

    def test_bad_url_refused(self):
        for url in ('https://github.com.evil.com/sunsimilarsun/OmniFlow/releases/download/v1/a.apk',
                    'http://github.com/sunsimilarsun/OmniFlow/releases/download/v1/a.apk',
                    'https://github.com/sunsimilarsun/OmniFlow/releases/download/v1/',
                    'https://github.com/sunsimilarsun/OmniFlow/releases/download/%2e%2e/a.apk'):
            self.assertFalse(m.official_url(url))

    def test_symlink_refused(self):
        link = Path(self.tmp.name)/'link.apk'
        try:
            link.symlink_to(self.base)
        except OSError as error:
            if getattr(error, 'winerror', None) == 1314:
                self.skipTest('Windows account cannot create symbolic links')
            raise
        with self.assertRaises(m.Refused):
            m.metadata(link)


if __name__ == '__main__':
    main()
