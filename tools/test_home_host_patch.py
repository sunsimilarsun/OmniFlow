"""Real XML/string/CLI behavior; does not imply platform authorization."""
from pathlib import Path
import importlib.util
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET
ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('home_patch', ROOT/'scripts/patch_home_host.py')
p = importlib.util.module_from_spec(spec); spec.loader.exec_module(p)
BASE = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-permission android:name="android.permission.INTERNET"/>
<application android:label="x"><activity android:name=".RouterEntryActivity" android:exported="true"/>
<activity android:name=".OmniHomeActivity" android:exported="true" android:theme="@style/OmniFlowHomeTheme">
<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.HOME"/><category android:name="android.intent.category.DEFAULT"/></intent-filter></activity>
<activity android:name=".MediaPlayerActivity" android:exported="false" android:supportsPictureInPicture="true"/>
<service android:name=".MediaDownloadService" android:exported="false"/></application></manifest>'''
class HomeHostTests(unittest.TestCase):
    def test_add_permission(self):
        tree=ET.fromstring(p.patch_text(BASE));self.assertEqual(len([n for n in tree.findall('uses-permission') if n.get(p.A+'name')==p.PERMISSION]),1)
    def test_idempotent(self):
        once=p.patch_text(BASE);self.assertEqual(p.patch_text(once),once)
    def test_other_bytes_preserved(self):
        once=p.patch_text(BASE);insertion='    <uses-permission android:name="'+p.PERMISSION+'" />\n    '
        self.assertEqual(once.replace(insertion,'',1),BASE)
    def test_private_player_and_download_unchanged(self):
        for text in (BASE,p.patch_text(BASE)):
            app=ET.fromstring(text).find('application');self.assertEqual(app.find("activity[@android:name='.MediaPlayerActivity']",{'android':p.A[1:-1]}).get(p.A+'exported'),'false')
    def test_no_home_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('.OmniHomeActivity','.OtherActivity'))
    def test_duplicate_home_refused(self):
        home=BASE[BASE.index('<activity android:name=".OmniHomeActivity"'):BASE.index('</activity>')+11]
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('</application>',home+'</application>'))
    def test_private_home_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('.OmniHomeActivity" android:exported="true"','.OmniHomeActivity" android:exported="false"'))
    def test_launcher_filter_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('category.HOME','category.LAUNCHER'))
    def test_view_filter_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('action.MAIN','action.VIEW'))
    def test_url_data_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('</intent-filter>','<data android:scheme="https"/></intent-filter>'))
    def test_bad_theme_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('@style/OmniFlowHomeTheme','@style/Other'))
    def test_restricted_permission_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(p.patch_text(BASE).replace(p.PERMISSION+'"',p.PERMISSION+'" android:maxSdkVersion="24"'))
    def test_duplicate_permission_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(p.patch_text(BASE).replace('<application','<uses-permission android:name="'+p.PERMISSION+'"/><application'))
    def test_malformed_xml_refused(self):
        with self.assertRaises(p.Refused):p.patch_text('<manifest>')
    def test_entity_refused(self):
        with self.assertRaises(p.Refused):p.patch_text('<!DOCTYPE a>'+BASE)
    def test_two_applications_refused(self):
        with self.assertRaises(p.Refused):p.patch_text(BASE.replace('</manifest>','<application/></manifest>'))
    def test_fully_qualified_name(self):
        self.assertIn(p.PERMISSION,p.patch_text(BASE.replace('.OmniHomeActivity','dev.omniflow.omniflow.OmniHomeActivity')))
    def test_bom_preserved(self):
        self.assertTrue(p.patch_text('\ufeff'+BASE).startswith('\ufeff'))
    def test_cli_dry_run_no_write(self):
        with tempfile.TemporaryDirectory() as d:
            file=Path(d)/'AndroidManifest.xml';file.write_text(BASE,encoding='utf-8')
            result=subprocess.run([sys.executable,str(ROOT/'scripts/patch_home_host.py'),str(file)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout);self.assertEqual(file.read_text(encoding='utf-8'),BASE)
    def test_cli_failure_no_write(self):
        with tempfile.TemporaryDirectory() as d:
            file=Path(d)/'AndroidManifest.xml';bad=BASE.replace('category.HOME','category.LAUNCHER');file.write_text(bad,encoding='utf-8')
            result=subprocess.run([sys.executable,str(ROOT/'scripts/patch_home_host.py'),str(file),'--apply'],capture_output=True,text=True)
            self.assertNotEqual(result.returncode,0);self.assertEqual(file.read_text(encoding='utf-8'),bad)
    def test_cli_apply_and_repeat(self):
        with tempfile.TemporaryDirectory() as d:
            file=Path(d)/'AndroidManifest.xml';file.write_text(BASE,encoding='utf-8')
            command=[sys.executable,str(ROOT/'scripts/patch_home_host.py'),str(file),'--apply']
            self.assertEqual(subprocess.run(command,capture_output=True).returncode,0)
            before=file.read_bytes();self.assertEqual(subprocess.run(command,capture_output=True).returncode,0);self.assertEqual(before,file.read_bytes())
if __name__=='__main__':unittest.main()
