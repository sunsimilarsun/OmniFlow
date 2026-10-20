#!/usr/bin/env python3
"""Verify Android translucent home wiring after Flutter host bootstrap."""
from pathlib import Path
from xml.etree import ElementTree as ET
root = Path(__file__).resolve().parents[1]
base = root / 'android/app/src/main'
manifest = ET.parse(base / 'AndroidManifest.xml').getroot()
ns = '{http://schemas.android.com/apk/res/android}'
app = manifest.find('application')
assert app is not None, 'Android application missing'
activity = next(a for a in app.findall('activity')
    if a.get(ns+'name') == '.MainActivity')
normal = [m.get(ns+'resource') for m in activity.findall('meta-data')
    if m.get(ns+'name') == 'io.flutter.embedding.android.NormalTheme']
assert normal == ['@style/OmniFlowGlassTheme'], normal
styles = ET.parse(base / 'res/values/omniflow_glass_theme.xml').getroot()
theme = next(s for s in styles.findall('style')
    if s.get('name') == 'OmniFlowGlassTheme')
items = {item.get('name'): (item.text or '').strip() for item in theme.findall('item')}
assert items['android:windowIsTranslucent'] == 'true'
assert items['android:windowBackground'] == '@android:color/transparent'
assert items['android:windowDimEnabled'] == 'false'
main = (base / 'kotlin/dev/omniflow/omniflow/MainActivity.kt').read_text()
assert 'BackgroundMode.transparent' in main
assert 'FLAG_BLUR_BEHIND' in main
print('Android translucent window and optional blur wiring verified.')
