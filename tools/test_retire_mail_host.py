"""Behavior tests of the real R00 host cleaner; no Flutter/Android SDK needed."""
from pathlib import Path
import importlib.util
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('retire_mail_host', ROOT / 'scripts/retire_mail_host.py')
cleaner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cleaner)

BASE_MANIFEST = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<uses-permission android:name="android.permission.INTERNET" />
<application><activity android:name=".RouterEntryActivity" android:exported="true" />
<service android:name=".MediaDownloadService" android:foregroundServiceType="dataSync" />
%s</application></manifest>'''
RECEIVER = '''<activity android:name="net.openid.appauth.RedirectUriReceiverActivity" android:exported="true">
<intent-filter><action android:name="android.intent.action.VIEW" />
<category android:name="android.intent.category.DEFAULT" />
<category android:name="android.intent.category.BROWSABLE" />
<data android:scheme="dev.omniflow.auth" android:host="oauth" /></intent-filter></activity>'''
GRADLE = '''plugins { id("com.android.application") }
android { defaultConfig { applicationId = "dev.omniflow.omniflow" } }
android {
    defaultConfig {
        manifestPlaceholders["appAuthRedirectScheme"] = "dev.omniflow.auth"
    }
}
dependencies { implementation("androidx.media3:media3-exoplayer:1.9.4") }
'''


class HostRetirementTests(unittest.TestCase):
    def make_host(self, folder, gradle=GRADLE, xml=None):
        root = Path(folder)
        g = root / 'app/build.gradle.kts'
        m = root / 'app/src/main/AndroidManifest.xml'
        m.parent.mkdir(parents=True)
        g.write_text(gradle, encoding='utf-8')
        m.write_text(BASE_MANIFEST % RECEIVER if xml is None else xml, encoding='utf-8')
        return root, g, m

    def test_removes_known_gradle_assignment_and_empty_block(self):
        got = cleaner.clean_gradle(GRADLE)
        self.assertNotIn('appAuthRedirectScheme', got)
        self.assertIn('applicationId = "dev.omniflow.omniflow"', got)
        self.assertIn('media3-exoplayer:1.9.4', got)

    def test_preserves_other_values_in_same_block(self):
        src = GRADLE.replace('        manifestPlaceholders',
            '        minSdk = 24\n        manifestPlaceholders')
        self.assertIn('minSdk = 24', cleaner.clean_gradle(src))

    def test_unknown_gradle_assignment_is_rejected(self):
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_gradle(GRADLE.replace('dev.omniflow.auth', 'other.feature'))

    def test_unrelated_empty_android_block_is_preserved(self):
        src = 'android { defaultConfig { } }\n'
        self.assertEqual(cleaner.clean_gradle(src), src)

    def test_fresh_host_is_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, _, _ = self.make_host(tmp, 'android { defaultConfig { minSdk = 24 } }\n',
                                        BASE_MANIFEST % '')
            self.assertEqual(cleaner.planned_changes(root), [])

    def test_known_receiver_removed_only(self):
        got = cleaner.clean_manifest(BASE_MANIFEST % RECEIVER)
        self.assertNotIn('RedirectUriReceiverActivity', got)
        self.assertIn('.RouterEntryActivity', got)
        self.assertIn('.MediaDownloadService', got)
        self.assertIn('android.permission.INTERNET', got)

    def test_placeholder_receiver_is_supported(self):
        got = cleaner.clean_manifest(BASE_MANIFEST % RECEIVER.replace(
            'dev.omniflow.auth', '${appAuthRedirectScheme}'))
        self.assertNotIn('RedirectUriReceiverActivity', got)

    def test_foreign_receiver_is_not_removed(self):
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest(BASE_MANIFEST % RECEIVER.replace('dev.omniflow.auth', 'foreign.auth'))

    def test_extra_receiver_filter_is_rejected(self):
        extra = '<intent-filter><action android:name="other.action"/></intent-filter>'
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest(BASE_MANIFEST % RECEIVER.replace('</activity>', extra + '</activity>'))

    def test_extra_receiver_attribute_is_rejected(self):
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest(BASE_MANIFEST % RECEIVER.replace('android:exported="true"',
                                                     'android:exported="true" android:label="custom"'))

    def test_duplicate_receiver_is_rejected(self):
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest(BASE_MANIFEST % (RECEIVER + RECEIVER))

    def test_unowned_scheme_is_rejected(self):
        xml = BASE_MANIFEST % '<activity android:name=".Other"><intent-filter><data android:scheme="dev.omniflow.auth"/></intent-filter></activity>'
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest(xml)

    def test_preflight_error_does_not_modify_gradle(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, g, _ = self.make_host(tmp, xml=BASE_MANIFEST % RECEIVER.replace('oauth', 'other'))
            before = g.read_bytes()
            with self.assertRaises(cleaner.RetirementError):
                cleaner.planned_changes(root)
            self.assertEqual(before, g.read_bytes())

    def test_repeat_apply_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, g, m = self.make_host(tmp)
            cleaner.apply_changes(cleaner.planned_changes(root))
            after = (g.read_bytes(), m.read_bytes())
            self.assertEqual(cleaner.planned_changes(root), [])
            cleaner.apply_changes(cleaner.planned_changes(root))
            self.assertEqual(after, (g.read_bytes(), m.read_bytes()))

    def test_crlf_and_bom_preserved(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, g, m = self.make_host(tmp)
            for p in (g, m):
                p.write_bytes(b'\xef\xbb\xbf' + p.read_text(encoding='utf-8').replace('\n', '\r\n').encode())
            cleaner.apply_changes(cleaner.planned_changes(root))
            for p in (g, m):
                self.assertTrue(p.read_bytes().startswith(b'\xef\xbb\xbf'))
                self.assertNotIn(b'\n', p.read_bytes().replace(b'\r\n', b''))

    def test_changed_after_preflight_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, g, m = self.make_host(tmp)
            changes = cleaner.planned_changes(root)
            m.write_text(BASE_MANIFEST % '', encoding='utf-8')
            before = g.read_bytes()
            with self.assertRaises(cleaner.RetirementError):
                cleaner.apply_changes(changes)
            self.assertEqual(g.read_bytes(), before)

    def test_host_symlink_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, g, _ = self.make_host(tmp)
            target = root / 'other.gradle.kts'
            target.write_bytes(g.read_bytes())
            g.unlink()
            try:
                g.symlink_to(target)
            except OSError:
                self.skipTest('Symlink creation not permitted')
            with self.assertRaises(cleaner.RetirementError):
                cleaner.planned_changes(root)

    def test_entity_declaration_rejected(self):
        with self.assertRaises(cleaner.RetirementError):
            cleaner.clean_manifest('<!DOCTYPE manifest [<!ENTITY x "y">]>' + BASE_MANIFEST % '')


if __name__ == '__main__':
    unittest.main()
