#!/usr/bin/env python3
"""Generated-Host content Sharesheet registration (no Flutter/SDK required)."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PATCH = ROOT / "scripts/patch_content_share_host.py"
NS = "{http://schemas.android.com/apk/res/android}"
FIXTURE = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <application>
    <activity android:name=".RouterEntryActivity" android:exported="true">
      <intent-filter><action android:name="android.intent.action.SEND" />
        <category android:name="android.intent.category.DEFAULT" />
        <data android:mimeType="text/plain" /></intent-filter>
    </activity>
  </application>
</manifest>
"""


class ContentShareHostTests(unittest.TestCase):
    def patch(self, path: Path) -> subprocess.CompletedProcess[str]:
        return subprocess.run([sys.executable, str(PATCH), str(path)],
                              text=True, capture_output=True)

    def test_additive_and_idempotent_in_existing_router_host(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "AndroidManifest.xml"
            path.write_text(FIXTURE, encoding="utf-8")
            first = self.patch(path)
            self.assertEqual(first.returncode, 0, first.stderr)
            once = path.read_bytes()
            second = self.patch(path)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual(path.read_bytes(), once)
            app = ET.fromstring(once).find("application")
            activities = {n.get(NS + "name"): n for n in app.findall("activity")}
            self.assertEqual(set(activities),
                             {".RouterEntryActivity", ".ContentShareActivity"})
            capture = activities[".ContentShareActivity"]
            self.assertEqual(capture.get(NS + "exported"), "true")
            self.assertEqual(capture.get(NS + "excludeFromRecents"), "true")
            filters = capture.findall("intent-filter")
            self.assertEqual(len(filters), 1)
            self.assertEqual([n.get(NS + "name") for n in filters[0].findall("action")],
                             ["android.intent.action.SEND"])
            self.assertEqual([n.get(NS + "mimeType") for n in filters[0].findall("data")],
                             ["text/plain"])

    def test_fail_closed_on_insecure_existing_activity(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "AndroidManifest.xml"
            path.write_text(FIXTURE, encoding="utf-8")
            self.assertEqual(self.patch(path).returncode, 0)
            unsafe = path.read_text(encoding="utf-8").replace(
                'android:name=".ContentShareActivity"\n            android:exported="true"',
                'android:name=".ContentShareActivity"\n            android:exported="false"')
            path.write_text(unsafe, encoding="utf-8")
            result = self.patch(path)
            self.assertEqual(result.returncode, 2)
            self.assertEqual(path.read_text(encoding="utf-8"), unsafe)

    def test_missing_application_is_rejected_without_rewriting_file(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "AndroidManifest.xml"
            path.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"/>',
                            encoding="utf-8")
            before = path.read_bytes()
            self.assertEqual(self.patch(path).returncode, 2)
            self.assertEqual(path.read_bytes(), before)


if __name__ == "__main__":
    unittest.main()
