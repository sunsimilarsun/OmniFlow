import importlib.util
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location(
    "patch_action_host", ROOT / "scripts" / "patch_action_host.py"
)
assert SPEC and SPEC.loader
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


BASE = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""


class ActionHostPatchTest(unittest.TestCase):
    def test_apply_adds_process_text_and_calendar_query_idempotently(self):
        first = MODULE.apply_patch(BASE)
        ok, issues = MODULE.inspect(first)
        self.assertTrue(ok, issues)
        self.assertIn("android.intent.action.PROCESS_TEXT", first)
        self.assertIn("android.intent.action.INSERT", first)
        self.assertIn('android:mimeType="vnd.android.cursor.dir/event"', first)
        self.assertIn('android:mimeType="text/plain"', first)
        self.assertEqual(MODULE.apply_patch(first), first)

    def test_false_export_is_repaired_only_by_apply(self):
        raw = BASE.replace('android:exported="true"', 'android:exported="false"')
        ok, issues = MODULE.inspect(raw)
        self.assertFalse(ok)
        self.assertTrue(any("exported" in issue for issue in issues))
        patched = MODULE.apply_patch(raw)
        self.assertIn('android:exported="true"', patched)
        self.assertNotIn('android:exported="false"', patched)

    def test_existing_queries_are_extended_not_replaced(self):
        raw = BASE.replace(
            "    <application>",
            """    <queries>
        <package android:name="com.example.keep" />
    </queries>
    <application>""",
        )
        patched = MODULE.apply_patch(raw)
        self.assertIn("com.example.keep", patched)
        self.assertEqual(patched.count("<queries>"), 1)
        self.assertIn("android.intent.action.INSERT", patched)

    def test_missing_main_activity_refuses(self):
        raw = BASE.replace(".MainActivity", ".OtherActivity")
        with self.assertRaises(MODULE.Refused):
            MODULE.apply_patch(raw)


if __name__ == "__main__":
    unittest.main()
