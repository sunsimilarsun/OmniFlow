import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("toolchain", Path(__file__).with_name("content_toolchain_report.py"))
tool = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(tool)

class ToolchainReportTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
    def put(self, name, text):
        p = self.root / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text, encoding="utf-8")
    def report(self): return tool.inspect_host(self.root)
    def test_absent_host_not_guessed(self):
        r = self.report(); self.assertEqual(r['files'], {}); self.assertEqual(r['plugins']['kotlin']['status'], 'unresolved')
    def test_kotlin_dsl_literals(self):
        self.put('android/settings.gradle.kts', 'id("org.jetbrains.kotlin.android") version "2.1.0" apply false\nid("com.android.application") version "8.9.1" apply false\n')
        self.assertEqual(self.report()['plugins']['kotlin']['values'], ['2.1.0'])
        self.assertEqual(self.report()['plugins']['agp']['values'], ['8.9.1'])
    def test_groovy_dsl_literal(self):
        self.put('android/settings.gradle', "id 'org.jetbrains.kotlin.android' version '2.1.0' apply false\n")
        self.assertEqual(self.report()['plugins']['kotlin']['values'], ['2.1.0'])
    def test_commented_versions_ignored(self):
        self.put('android/settings.gradle.kts', '// id("org.jetbrains.kotlin.android") version "2.0.0"\n/*\nid("org.jetbrains.kotlin.android") version "9.0.0"\n*/')
        self.assertEqual(self.report()['plugins']['kotlin']['values'], [])
    def test_catalog_not_evaluated(self):
        self.put('android/settings.gradle.kts', 'alias(libs.plugins.kotlin.android) apply false')
        self.put('android/gradle/libs.versions.toml', '[versions]\nkotlin = "2.1.0"')
        self.assertEqual(self.report()['plugins']['kotlin']['status'], 'unresolved')
    def test_conflicting_versions_ambiguous(self):
        self.put('android/settings.gradle.kts', 'id("org.jetbrains.kotlin.android") version "2.1.0"\nid("org.jetbrains.kotlin.android") version "2.2.0"')
        self.assertEqual(self.report()['plugins']['kotlin']['status'], 'ambiguous')
    def test_delegated_sdk_not_claimed(self):
        self.put('android/app/build.gradle.kts', 'compileSdk = flutter.compileSdkVersion\nminSdk = 24')
        self.assertEqual(self.report()['sdk_literals']['compileSdk']['status'], 'unresolved')
        self.assertEqual(self.report()['sdk_literals']['minSdk']['values'], ['24'])
    def test_url_credentials_not_exported(self):
        self.put('android/gradle/wrapper/gradle-wrapper.properties', 'distributionUrl=https\\://user:SECRET@private.example/gradle-8.12-all.zip?token=SECRET\n')
        r = self.report(); self.assertEqual(r['gradle_wrapper']['values'], ['8.12'])
        self.assertNotIn('SECRET', json.dumps(r)); self.assertNotIn('private.example', json.dumps(r))
    def test_unselected_does_not_install(self):
        self.put('android/app/build.gradle.kts', '// no Room configured\n')
        before = (self.root / 'android/app/build.gradle.kts').read_bytes()
        r = self.report(); self.assertEqual(r['dependency_selection'], 'NOT_SELECTED'); self.assertFalse(r['android_build_verified'])
        self.assertEqual(before, (self.root / 'android/app/build.gradle.kts').read_bytes())
    def test_explicit_room_literals_reported_only(self):
        self.put('android/app/build.gradle.kts', 'implementation("androidx.room:room-runtime:2.8.4")\nksp("androidx.room:room-compiler:2.8.4")')
        self.assertEqual(self.report()['room_literals']['values'], ['2.8.4'])
    def test_secrets_and_local_properties_not_read(self):
        self.put('android/local.properties', 'sdk.dir=SECRET')
        self.put('android/key.properties', 'storePassword=SECRET')
        self.assertNotIn('SECRET', json.dumps(self.report())); self.assertEqual(self.report()['files'], {})
    def test_missing_runtime_not_faked(self):
        r = self.report(); self.assertEqual(r['jdk_runtime'], 'not_probed'); self.assertEqual(r['flutter_runtime'], 'not_probed')

if __name__ == '__main__': unittest.main()
