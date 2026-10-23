#!/usr/bin/env python3
"""Verify translucency is configured at Activity creation, not only post-launch."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
base = root / 'android/app/src/main'
android = '{http://schemas.android.com/apk/res/android}'
manifest = ET.parse(base / 'AndroidManifest.xml').getroot()
app = manifest.find('application')
assert app is not None
activities = [node for node in app.findall('activity')
    if node.get(android+'name') == '.MainActivity']
assert len(activities) == 1, 'Missing MainActivity'
activity = activities[0]
assert activity.get(android+'theme') == '@style/OmniFlowGlassLaunchTheme', (
    'Translucent theme must be the Activity START theme, not just NormalTheme')
normal = [node.get(android+'resource') for node in activity.findall('meta-data')
    if node.get(android+'name') == 'io.flutter.embedding.android.NormalTheme']
assert normal == ['@style/OmniFlowGlassTheme'], normal

styles = ET.parse(base/'res/values/omniflow_glass_theme.xml').getroot()
for name in ('OmniFlowGlassLaunchTheme', 'OmniFlowGlassTheme'):
    matches = [s for s in styles.findall('style') if s.get('name') == name]
    assert len(matches) == 1, name
    items = {node.get('name'): (node.text or '').strip()
        for node in matches[0].findall('item')}
    assert items.get('android:windowIsTranslucent') == 'true', name
    assert items.get('android:windowBackground') == '@android:color/transparent', name

main = (base/'kotlin/dev/omniflow/omniflow/MainActivity.kt').read_text(encoding="utf-8")
assert 'BackgroundMode.transparent' in main
assert 'setBackgroundDrawableResource(android.R.color.transparent)' in main
assert 'window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)' not in main, (
    'Forced system blur may black out desktop wallpaper on some Android ROMs')
print('Activity launch theme, Flutter transparency and IME-safe window wiring verified.')
