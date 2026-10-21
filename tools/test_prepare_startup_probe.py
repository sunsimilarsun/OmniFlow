#!/usr/bin/env python3
"""Pure tests for disposable Profile APK applicationId isolation."""
import unittest

from prepare_startup_probe import (
    BASE_ID, PROBE_ID, PROBE_LABEL, patch_gradle, patch_manifest,
)


class StartupProbeTests(unittest.TestCase):
    def test_application_id_and_namespace(self):
        build = (
            'android {\n'
            f'    namespace = "{BASE_ID}"\n'
            f'    defaultConfig {{\n        applicationId = "{BASE_ID}"\n    }}\n'
            '}\n'
        )
        updated = patch_gradle(build)
        self.assertIn(f'applicationId = "{PROBE_ID}"', updated)
        self.assertIn(f'namespace = "{BASE_ID}"', updated)
        self.assertEqual(patch_gradle(updated), updated)

    def test_manifest_label_and_task_affinity(self):
        manifest = (
            '<manifest><application android:label="omniflow">'
            f'<activity android:name=".RouterEntryActivity" android:taskAffinity="{BASE_ID}.router"/>'
            '<activity android:name=".MainActivity" android:taskAffinity=""/>'
            '</application></manifest>'
        )
        modified = patch_manifest(manifest)
        self.assertIn(PROBE_LABEL, modified)
        self.assertIn(f'{PROBE_ID}.router', modified)
        self.assertIn(f'{PROBE_ID}.workspace', modified)
        self.assertEqual(patch_manifest(modified), modified)

    def test_isolate_native_browser_document_affinity(self):
        manifest = (
            '<manifest><application>'
            f'<activity android:name=".RouterEntryActivity" android:taskAffinity="{BASE_ID}.router"/>'
            f'<activity android:name=".BrowserActivity" android:taskAffinity="{BASE_ID}.browser"/>'
            '<activity android:name=".MainActivity" android:taskAffinity=""/>'
            '</application></manifest>'
        )
        patched = patch_manifest(manifest)
        self.assertIn(f'{PROBE_ID}.browser', patched)
        self.assertNotIn(f'android:taskAffinity="{BASE_ID}.browser"', patched)
        self.assertEqual(patch_manifest(patched), patched)

    def test_generated_main_with_custom_task_affinity(self):
        manifest = (
            '<manifest><application>'
            f'<activity android:name=".RouterEntryActivity" android:taskAffinity="{BASE_ID}.router"/>'
            '<activity android:name=".MainActivity" android:taskAffinity="custom.workspace"/>'
            '</application></manifest>'
        )
        result = patch_manifest(manifest)
        self.assertIn(f'{PROBE_ID}.workspace', result)
        self.assertNotIn('custom.workspace', result)

    def test_missing_authoritative_data_rejected(self):
        with self.assertRaises(ValueError):
            patch_gradle("namespace = \"dev.omniflow.omniflow\"")
        with self.assertRaises(ValueError):
            patch_manifest("<manifest><application /></manifest>")


if __name__ == "__main__":
    unittest.main()
