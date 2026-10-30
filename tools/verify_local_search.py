#!/usr/bin/env python3
"""Check that on-device search only requests narrowly scoped read permissions."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
ns = '{http://schemas.android.com/apk/res/android}'
manifest = ET.parse(root / 'android/app/src/main/AndroidManifest.xml').getroot()
permissions = {x.get(ns+'name') for x in manifest.findall('uses-permission')}
assert 'android.permission.READ_CONTACTS' in permissions
assert 'android.permission.READ_CALENDAR' in permissions
assert 'android.permission.QUERY_ALL_PACKAGES' not in permissions
assert 'android.permission.READ_SMS' not in permissions
assert 'android.permission.READ_CALL_LOG' not in permissions
assert 'android.permission.WRITE_CONTACTS' not in permissions
assert 'android.permission.WRITE_CALENDAR' not in permissions

native = root/'android/app/src/main/kotlin/dev/omniflow/omniflow'
assert (native/'SystemSearchBridge.kt').exists()
content = (native/'SystemSearchBridge.kt').read_text(encoding="utf-8")
assert 'requestPermissions(arrayOf(permission), requestCode)' in content
assert 'checkSelfPermission(permission)' in content
assert 'searchLocalContent' in content
assert 'openLocalResult' in content
assert 'NativeLocalSearch.openAsync' in content
assert 'getLaunchIntentForPackage' in (native/'NativeLocalSearch.kt').read_text(encoding='utf-8')
assert 'onPermissionsResult' in content
assert 'SystemSearchBridge(this)' in (native/'MainActivity.kt').read_text(encoding="utf-8")
print('On-device search, limited permissions and native bridge verified.')
