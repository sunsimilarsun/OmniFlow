"""Behavior tests for additive Player/PiP manifest migration; SDK independent."""
from pathlib import Path
import importlib.util
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
SCRIPT=ROOT/'scripts/patch_player_host.py'
spec=importlib.util.spec_from_file_location('player_host',SCRIPT)
mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod)
BASE='''<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.omniflow.omniflow">
 <uses-permission android:name="android.permission.INTERNET" />
 <application android:label="OmniFlow">
  <!-- unrelated exact text remains -->
  <activity android:name=".MediaPlayerActivity" android:exported="false" android:theme="@style/OmniFlowBrowserTheme" />
  <service android:name=".MediaDownloadService" android:exported="false" android:foregroundServiceType="dataSync" />
 </application>
</manifest>'''
NS=mod.NS
class PlayerHostTests(unittest.TestCase):
    def host_fixture(self, directory):
        android = Path(directory) / 'android'
        manifest = android / 'app/src/main/AndroidManifest.xml'
        manifest.parent.mkdir(parents=True)
        manifest.write_text(BASE, encoding='utf-8')
        gradle = android / 'app/build.gradle.kts'
        gradle.write_text('plugins { id("com.android.application") }\n', encoding='utf-8')
        service = manifest.parent / 'kotlin/dev/omniflow/omniflow/MediaPlaybackService.kt'
        return manifest, gradle, service
    def test_add_private_pip_and_receiver(self):
        root=ET.fromstring(mod.rewrite(BASE));app=root.find('application')
        self.assertEqual(app.find('activity').get(NS+'supportsPictureInPicture'),'true')
        self.assertEqual(app.find('receiver').get(NS+'exported'),'false')
    def test_required_config_is_exact(self):
        a=ET.fromstring(mod.rewrite(BASE)).find('application/activity')
        self.assertEqual(set(a.get(NS+'configChanges').split('|')),set(mod.CONFIG))
    def test_idempotent_exact_bytes(self):
        once=mod.rewrite(BASE);self.assertEqual(mod.rewrite(once),once)
    def test_preserve_theme_service_comment_permission(self):
        text=mod.rewrite(BASE)
        for s in ['@style/OmniFlowBrowserTheme','<!-- unrelated exact text remains -->','android:foregroundServiceType="dataSync"','<uses-permission android:name="android.permission.INTERNET" />']:
            self.assertIn(s,text)
        self.assertNotIn('SYSTEM_ALERT_WINDOW',text)
    def test_preserve_other_config(self):
        src=BASE.replace('android:theme=', 'android:configChanges="keyboardHidden|uiMode" android:theme=')
        text=mod.rewrite(src);self.assertIn('keyboardHidden|uiMode|orientation',text)
    def test_existing_flags_not_duplicated(self):
        src=BASE.replace('android:theme=', 'android:configChanges="orientation|screenSize" android:theme=')
        a=ET.fromstring(mod.rewrite(src)).find('application/activity')
        self.assertEqual(len(a.get(NS+'configChanges').split('|')),4)
    def test_existing_false_can_be_enabled(self):
        self.assertIn('supportsPictureInPicture="true"',mod.rewrite(BASE.replace('android:theme=', 'android:supportsPictureInPicture="false" android:theme=')))
    def test_fully_qualified_name(self):
        text=mod.rewrite(BASE.replace('".MediaPlayerActivity"','"dev.omniflow.omniflow.MediaPlayerActivity"'))
        self.assertIn('supportsPictureInPicture="true"',text)
    def test_exported_player_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('android:exported="false"','android:exported="true"',1))
    def test_player_filter_refused(self):
        src=BASE.replace('android:theme="@style/OmniFlowBrowserTheme" />','android:theme="@style/OmniFlowBrowserTheme"><intent-filter /></activity>')
        with self.assertRaises(ValueError):mod.rewrite(src)
    def test_missing_player_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('.MediaPlayerActivity','.OtherActivity'))
    def test_duplicate_player_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('</application>','<activity android:name=".MediaPlayerActivity" android:exported="false" /></application>'))
    def test_unsafe_receiver_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('</application>','<receiver android:name=".PlayerPipActionReceiver" android:exported="true" /></application>'))
    def test_receiver_filter_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('</application>','<receiver android:name=".PlayerPipActionReceiver" android:exported="false"><intent-filter/></receiver></application>'))
    def test_unknown_expression_refused(self):
        with self.assertRaises(ValueError):mod.rewrite(BASE.replace('android:theme=', 'android:supportsPictureInPicture="${pip}" android:theme='))
    def test_bom_preserved(self):
        text=mod.rewrite('\ufeff'+BASE);self.assertTrue(text.startswith('\ufeff'));self.assertEqual(mod.rewrite(text),text)
    def test_doctype_refused(self):
        with self.assertRaises(ValueError):mod.rewrite('<!DOCTYPE manifest>'+BASE)
    def test_incomplete_xml_refused(self):
        with self.assertRaises(ET.ParseError):mod.rewrite(BASE[:-20])
    def test_default_cli_readonly(self):
        with tempfile.TemporaryDirectory() as d:
            f,gradle,service=self.host_fixture(d)
            initial_gradle=gradle.read_bytes()
            p=subprocess.run([sys.executable,str(SCRIPT),str(f)],capture_output=True)
            self.assertEqual(p.returncode,0,p.stderr);self.assertEqual(f.read_text(encoding='utf-8'),BASE)
            self.assertEqual(gradle.read_bytes(),initial_gradle)
            self.assertFalse(service.exists())
    def test_cli_apply_then_noop(self):
        with tempfile.TemporaryDirectory() as d:
            f,gradle,service=self.host_fixture(d)
            snapshot=None
            for _ in range(2):
                p=subprocess.run([sys.executable,str(SCRIPT),str(f),'--apply'],capture_output=True)
                self.assertEqual(p.returncode,0,p.stderr)
                files={path.relative_to(d):path.read_bytes() for path in Path(d).rglob('*')
                       if path.is_file()}
                if snapshot is None:snapshot=files
                else:self.assertEqual(files,snapshot)
            self.assertEqual(f.read_text(encoding='utf-8'),mod.rewrite(BASE))
            self.assertEqual(gradle.read_text(encoding='utf-8').count(
                'androidx.media3:media3-session:' + mod.MEDIA3_VERSION),1)
            self.assertEqual(service.read_bytes(),(ROOT/'native/android/MediaPlaybackService.kt').read_bytes())
            self.assertEqual(set(snapshot),{path.relative_to(d) for path in (f,gradle,service)})
    def test_invalid_apply_does_not_write(self):
        with tempfile.TemporaryDirectory() as d:
            f=Path(d)/'AndroidManifest.xml';bad=BASE.replace('.MediaPlayerActivity','.Other');f.write_text(bad,encoding='utf-8')
            p=subprocess.run([sys.executable,str(SCRIPT),str(f),'--apply'],capture_output=True)
            self.assertNotEqual(p.returncode,0);self.assertEqual(f.read_text(encoding='utf-8'),bad)
    def test_symlink_refused(self):
        with tempfile.TemporaryDirectory() as d:
            f=Path(d)/'original.xml';f.write_text(BASE,encoding='utf-8');link=Path(d)/'AndroidManifest.xml'
            try:link.symlink_to(f)
            except OSError:self.skipTest('Symlink creation unavailable')
            p=subprocess.run([sys.executable,str(SCRIPT),str(link),'--apply'],capture_output=True)
            self.assertNotEqual(p.returncode,0);self.assertEqual(f.read_text(encoding='utf-8'),BASE)
if __name__=='__main__':unittest.main()
