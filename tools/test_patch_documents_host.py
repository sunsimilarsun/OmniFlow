"""Deferred tests for non-exported SAF picker host registration.

Do not execute until the coordinated R3 acceptance round.
"""
import importlib.util
from pathlib import Path
import unittest

PROJECT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "patch_documents_host", PROJECT / "scripts" / "patch_documents_host.py")
module = importlib.util.module_from_spec(spec)
assert spec.loader is not None
spec.loader.exec_module(module)

BASE = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<application android:label="OmniFlow"></application>
</manifest>'''


class DocumentsHostPatchTest(unittest.TestCase):
    def test_add_once_and_idempotent(self):
        updated = module.plan(BASE)
        self.assertIn('android:name=".content.DocumentsPickerActivity"', updated)
        self.assertEqual(updated, module.plan(updated))
        self.assertEqual(updated.count('.content.DocumentsPickerActivity'), 1)

    def test_reject_exported_picker(self):
        unsafe = module.plan(BASE).replace(
            'android:exported="false"', 'android:exported="true"')
        with self.assertRaises(ValueError):
            module.plan(unsafe)

    def test_reject_duplicate_picker(self):
        present = module.plan(BASE)
        marker = '<activity android:name=".content.DocumentsPickerActivity" android:exported="false" android:theme="@android:style/Theme.Translucent.NoTitleBar"/>'
        duplicate = present.replace('</application>', marker + '</application>')
        with self.assertRaises(ValueError):
            module.plan(duplicate)

    def test_preserve_other_manifest_content(self):
        updated = module.plan(BASE)
        self.assertIn('android:label="OmniFlow"', updated)
        self.assertNotIn('MANAGE_EXTERNAL_STORAGE', updated)


if __name__ == '__main__':
    unittest.main()
