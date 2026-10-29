import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
from stage_core_profile import patch_manifest
import tempfile

ROOT=Path(__file__).resolve().parents[1]
A='{http://schemas.android.com/apk/res/android}'

class ZipOnlyDeliveryTest(unittest.TestCase):
    def test_retired_installer_has_no_source_or_rpc(self):
        for name in ('ModuleInstallActivity','ModuleSplitApkInspector','ModuleSplitInstallPolicy','BrowserSplitInstallPolicy'):
            self.assertFalse((ROOT/'native/android'/f'{name}.kt').exists())
        for name in ('build_dynamic_splits.ps1',):self.assertFalse((ROOT/'scripts'/name).exists())
        native=(ROOT/'native/android/MainActivity.kt').read_text(encoding='utf-8')
        dart=(ROOT/'lib/src/modules/module_center_page.dart').read_text(encoding='utf-8')
        self.assertNotIn('"openModuleInstaller"',native)
        self.assertNotIn("'openModuleInstaller'",dart)
        self.assertNotIn('dynamic_split',dart)
        self.assertIn("'openZipProbeInstaller'",dart)
        profile=(ROOT/'native/android/ModuleBuildProfile.kt').read_text(encoding='utf-8')
        self.assertNotIn('splitNames',profile)

    def test_generated_core_manifest_has_zip_host_but_no_apk_installer_permission(self):
        with tempfile.TemporaryDirectory() as temp:
            file=Path(temp)/'AndroidManifest.xml'
            file.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:name="${applicationName}"><activity android:name=".MainActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>''', encoding='utf-8')
            patch_manifest(file)
            doc=ET.parse(file).getroot()
            self.assertNotIn('android.permission.REQUEST_INSTALL_PACKAGES',{p.get(A+'name') for p in doc.findall('uses-permission')})
            activities={a.get(A+'name'):a for a in doc.find('application').findall('activity')}
            self.assertNotIn('.ModuleInstallActivity',activities)
            for name in ('.BrowserHostActivity','.ZipProbeInstallActivity'):
                self.assertEqual('false',activities[name].get(A+'exported'))

    def test_browser_implementation_is_outside_core(self):
        owners=json.loads((ROOT/'modules/source_owners.json').read_text(encoding='utf-8'))['sources']
        self.assertEqual('core',owners['native/android/BrowserHostActivity.kt'])
        self.assertEqual('core',owners['native/android/HostedBrowserScreen.kt'])
        self.assertEqual('browser',owners['native/android/BrowserActivity.kt'])
        self.assertEqual('browser',owners['native/android/BrowserSubscriptionsActivity.kt'])

if __name__=='__main__':unittest.main()
