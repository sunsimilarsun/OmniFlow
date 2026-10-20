#!/usr/bin/env python3
"""Check the intentionally restricted accessibility registration."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
ns = '{http://schemas.android.com/apk/res/android}'
manifest = ET.parse(root / 'android/app/src/main/AndroidManifest.xml')
app = manifest.getroot().find('application')
assert app is not None
services = [s for s in app.findall('service') if s.get(ns + 'name') == '.OmniFlowAccessibilityService']
assert len(services) == 1, 'AccessibilityService missing or duplicated'
service = services[0]
assert service.get(ns + 'permission') == 'android.permission.BIND_ACCESSIBILITY_SERVICE'
assert service.get(ns + 'exported') == 'true'
assert any(a.get(ns + 'name') == 'android.accessibilityservice.AccessibilityService'
    for filt in service.findall('intent-filter') for a in filt.findall('action'))
assert any(m.get(ns + 'name') == 'android.accessibilityservice'
    and m.get(ns + 'resource') == '@xml/omniflow_accessibility_service'
    for m in service.findall('meta-data'))
config = ET.parse(root / 'android/app/src/main/res/xml/omniflow_accessibility_service.xml').getroot()
assert config.get(ns + 'canRetrieveWindowContent') == 'false'
assert config.get(ns + 'canPerformGestures') == 'false'
print('无障碍服务 Manifest 检查通过。')
