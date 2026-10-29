"""Offline fixture checks for the Media native dynamic-feature staging boundary."""
import json
from pathlib import Path
import tempfile
import unittest

import stage_media_split_experiment as m


class StageMediaSplitTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.stage = self.root / 'stage'
        a = self.stage / 'android'
        for rel in ('feature/src/main', 'app/src/main/assets/omniflow'):
            (a / rel).mkdir(parents=True)
        (a/'settings.gradle.kts').write_text(
            'plugins {\n id("com.android.application") version "8.11.1" apply false\n}\n'
            'include(":core")\ninclude(":feature")\n', encoding='utf-8')
        (a/'app/build.gradle.kts').write_text(
            'plugins {}\nandroid {\n namespace = "base"\n}\n'
            'dependencies {\n    implementation(project(":core"))\n'
            '    implementation(project(":feature"))\n}\n', encoding='utf-8')
        (a/'feature/build.gradle.kts').write_text(
            'plugins {\n    id("com.android.library")\n}\nandroid {\n'
            ' namespace = "dev.omniflow.omniflow.library_media"\n}\n'
            'dependencies {\n    implementation(project(":core"))\n}\n', encoding='utf-8')
        (a/'feature/src/main/AndroidManifest.xml').write_text(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '  <application android:usesCleartextTraffic="true">'
            '<activity android:name="dev.omniflow.omniflow.MediaPlayerActivity" />'
            '</application>\n</manifest>', encoding='utf-8')
        (a/'app/src/main/assets/omniflow/module_profile.json').write_text(
            json.dumps({'profile':'media','installedModules':['media'],'schemaVersion':1}),
            encoding='utf-8')
        (self.stage/'MODULE_STAGE_STATUS.json').write_text(
            json.dumps({'module':'media','dynamicSplit':False}), encoding='utf-8')

    def test_generates_real_dynamic_feature_and_core_only_base_profile(self):
        result = m.transform(self.stage)
        self.assertEqual(result['splitIdExpected'],'media')
        self.assertFalse(result['aabBuilt'])
        settings=(self.stage/'android/settings.gradle.kts').read_text(encoding='utf-8')
        app=(self.stage/'android/app/build.gradle.kts').read_text(encoding='utf-8')
        feature=(self.stage/'android/media/build.gradle.kts').read_text(encoding='utf-8')
        manifest=(self.stage/'android/media/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertIn('com.android.dynamic-feature',settings)
        self.assertIn('include(":media")',settings)
        self.assertIn('dynamicFeatures += setOf(":media")',app)
        self.assertNotIn('implementation(project(":feature"))',app)
        self.assertIn('implementation(project(":app"))',feature)
        self.assertIn('<dist:on-demand />',manifest)
        self.assertIn('name="dev.omniflow.omniflow.MediaPlayerActivity"',manifest)
        self.assertEqual(json.loads(
            (self.stage/'android/app/src/main/assets/omniflow/module_profile.json')
            .read_text(encoding='utf-8'))['installedModules'],[])
        self.assertTrue((self.stage/'android/media/src/main/res/values/'
                         'omniflow_media_split_strings.xml').is_file())
        self.assertFalse((self.stage/'android/feature').exists())

    def test_refuses_second_transform_without_destroying_first(self):
        m.transform(self.stage)
        before=(self.stage/'android/settings.gradle.kts').read_text(encoding='utf-8')
        with self.assertRaises(m.SplitStageRejected):
            m.transform(self.stage)
        self.assertEqual((self.stage/'android/settings.gradle.kts').read_text(encoding='utf-8'),before)

    def test_rejects_improper_owner_profile_before_mutations(self):
        profile=self.stage/'android/app/src/main/assets/omniflow/module_profile.json'
        profile.write_text(json.dumps({'profile':'core','installedModules':[]}), encoding='utf-8')
        with self.assertRaises(m.SplitStageRejected):
            m.transform(self.stage)
        self.assertFalse((self.stage/'android/media').exists())

    def test_rejects_unexpected_agp_header(self):
        (self.stage/'android/settings.gradle.kts').write_text('include(":feature")', encoding='utf-8')
        with self.assertRaises(m.SplitStageRejected):
            m.transform(self.stage)
        self.assertTrue((self.stage/'android/feature').exists())

    def test_rejects_malformed_manifest(self):
        (self.stage/'android/feature/src/main/AndroidManifest.xml').write_text('<manifest>', encoding='utf-8')
        with self.assertRaises(m.SplitStageRejected):
            m.transform(self.stage)
        self.assertFalse((self.stage/'android/media').exists())


if __name__ == '__main__':
    unittest.main()
