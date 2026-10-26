"""R00 source guards, not substitutes for Flutter/JVM/device execution."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[1]

def read(path):
    return (ROOT / path).read_text(encoding='utf-8-sig')

class MailRetirementContractTests(unittest.TestCase):
    def test_retired_business_files_absent(self):
        for path in ('lib/src/pages/mail_accounts_page.dart',
                     'lib/src/pages/mail_compose_page.dart',
                     'lib/src/services/read_only_mail_service.dart',
                     'lib/src/services/mail_composition.dart'):
            self.assertFalse((ROOT / path).exists(), path)

    def test_no_active_provider_imports_or_endpoints(self):
        for prefix, extension in (('lib', '*.dart'), ('native/android', '*.kt')):
            for path in (ROOT / prefix).rglob(extension):
                if '/test/' in path.as_posix():
                    continue
                text = path.read_text(encoding='utf-8-sig')
                for forbidden in ('package:google_sign_in/', 'package:flutter_appauth/',
                                  'gmail.googleapis.com', 'graph.microsoft.com',
                                  'GoogleSignIn.instance', 'authorizeAndExchangeCode'):
                    self.assertNotIn(forbidden, text, str(path))

    def test_old_route_is_a_tombstone_not_another_mail_app(self):
        main = read('lib/main.dart')
        page = read('lib/src/pages/retired_mail_page.dart')
        self.assertIn("'/mail': (_) => const RetiredMailPage()", main)
        self.assertNotIn('MailAccountsPage', main)
        self.assertIn('功能已移除', page)
        for forbidden in ('HttpClient', 'openUrl', 'launchUrl', 'MailAccountsPage'):
            self.assertNotIn(forbidden, page)

    def test_only_known_secure_keys_with_fail_closed_options(self):
        cleanup = read('lib/src/services/legacy_mail_retirement.dart')
        self.assertIn('mail_ms_refresh_v1', cleanup)
        self.assertIn('mail_ms_send_consent_v1', cleanup)
        self.assertIn('resetOnError: false', cleanup)
        self.assertIn('migrateOnAlgorithmChange: false', cleanup)
        self.assertIn('await _store.contains(key)', cleanup)
        for forbidden in ('deleteAll(', 'readAll(', 'print(', 'debugPrint(', 'HttpClient('):
            self.assertNotIn(forbidden, cleanup)

    def test_cleanup_is_after_workspace_first_frame_not_router_or_home(self):
        main = read('lib/main.dart')
        self.assertIn('addPostFrameCallback', main)
        self.assertLess(main.index('runApp('), main.index('LegacyMailRetirement.instance.run()'))
        for path in ('native/android/RouterEntryActivity.kt', 'native/android/OmniHomeActivity.kt'):
            self.assertNotIn('retireLegacyMail(', read(path))
            self.assertNotIn('LegacyMailRetirement', read(path))

    def test_snapshot_deletion_does_not_clear_shared_store(self):
        store = read('native/android/HomeSnapshotStore.kt')
        cleanup = store.split('fun retireLegacyMail(', 1)[1]
        self.assertIn('.remove("Gmail").remove("Outlook").commit()', cleanup)
        self.assertNotIn('.clear()', store)
        self.assertNotIn('.remove("rss")', store)
        self.assertNotIn('.remove("lastUpdate")', store)
        self.assertIn('"omniflow_home_summary_v1"', store)
        self.assertIn('"FEATURE_REMOVED"', read('native/android/MainActivity.kt'))

    def test_oauth_dependencies_and_host_injection_removed(self):
        pubspec = read('pubspec.yaml')
        self.assertNotIn('google_sign_in:', pubspec)
        self.assertNotIn('flutter_appauth:', pubspec)
        self.assertIn('flutter_secure_storage:', pubspec)
        for path in ('scripts/bootstrap.sh', 'scripts/bootstrap.ps1'):
            script = read(path)
            self.assertIn('retire_mail_host.py', script)
            self.assertNotIn('appAuthRedirectScheme', script)
            self.assertNotIn('dev.omniflow.auth', script)

    def test_existing_rss_and_router_guards_remain(self):
        for path in ('test/rss_initial_lifecycle_test.dart', 'test/dialog_lifecycle_test.dart',
                     'test/support/legacy_router/searchevo_importer.dart',
                     'test/keyboard_dock_test.dart', 'tools/verify_saved_media_reuse.py'):
            self.assertTrue((ROOT / path).is_file(), path)
        rss = read('test/rss_initial_lifecycle_test.dart')
        self.assertIn('direct RSS cold start mounts only RSS', rss)
        self.assertIn('folder selection stays valid', rss)

if __name__ == '__main__':
    unittest.main()
