#!/usr/bin/env python3
"""Validate optional HOME and declare Widget binding capability; no permission grant."""
from __future__ import annotations
import argparse
import os
from pathlib import Path
import re
import tempfile
from xml.etree import ElementTree as ET

A = '{http://schemas.android.com/apk/res/android}'
PERMISSION = 'android.permission.BIND_APPWIDGET'

class Refused(ValueError):
    pass

def patch_text(text: str) -> str:
    if len(text.encode('utf-8')) > 1024 * 1024 or re.search(r'<!\s*(DOCTYPE|ENTITY)', text, re.I):
        raise Refused('Unsupported or oversized manifest')
    try:
        root = ET.fromstring(text)
    except ET.ParseError as exc:
        raise Refused('Invalid manifest XML') from exc
    if root.tag != 'manifest':
        raise Refused('Missing manifest root')
    apps = root.findall('application')
    if len(apps) != 1:
        raise Refused('Expected one application')
    homes = [node for node in apps[0].findall('activity') if node.get(A+'name') in
             ('.OmniHomeActivity', 'dev.omniflow.omniflow.OmniHomeActivity')]
    if len(homes) != 1:
        raise Refused('Expected one HOME activity')
    home = homes[0]
    if home.get(A+'exported') != 'true' or home.get(A+'theme') != '@style/OmniFlowHomeTheme':
        raise Refused('Unexpected HOME exposure/theme')
    filters = home.findall('intent-filter')
    if len(filters) != 1 or filters[0].findall('data'):
        raise Refused('Unexpected HOME intent filters')
    actions = [n.get(A+'name') for n in filters[0].findall('action')]
    categories = [n.get(A+'name') for n in filters[0].findall('category')]
    if actions != ['android.intent.action.MAIN'] or sorted(categories) != sorted([
            'android.intent.category.DEFAULT', 'android.intent.category.HOME']):
        raise Refused('HOME must not be another Router/LAUNCHER')
    permissions = [p for p in root.findall('uses-permission') if p.get(A+'name') == PERMISSION]
    if len(permissions) > 1:
        raise Refused('Duplicate Widget permission')
    if permissions:
        if set(permissions[0].attrib) != {A+'name'}:
            raise Refused('Existing Widget permission has unexpected restrictions')
        return text
    match = re.search(r'<application\b', text)
    if not match:
        raise Refused('Application token missing')
    insertion = '    <uses-permission android:name="' + PERMISSION + '" />\n    '
    updated = text[:match.start()] + insertion + text[match.start():]
    ET.fromstring(updated)
    return updated

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--apply', action='store_true')
    args = parser.parse_args()
    try:
        if args.manifest.is_symlink() or not args.manifest.is_file():
            raise Refused('Pass a regular manifest file')
        original = args.manifest.read_bytes()
        changed = patch_text(original.decode('utf-8')).encode('utf-8')
        if args.apply and changed != original:
            name = None
            try:
                with tempfile.NamedTemporaryFile('wb', dir=args.manifest.parent, prefix='.home-host-', delete=False) as out:
                    name = Path(out.name); out.write(changed); out.flush(); os.fsync(out.fileno())
                os.chmod(name, args.manifest.stat().st_mode & 0o777)
                os.replace(name, args.manifest); name = None
            finally:
                if name is not None: name.unlink(missing_ok=True)
        print('HOME/Widget declaration validated; ' + ('updated' if args.apply and changed != original else 'unchanged or read-only') + '. No system authorization performed.')
        return 0
    except (Refused, OSError, UnicodeError) as exc:
        print('REFUSED: ' + str(exc)); return 2
if __name__ == '__main__':
    raise SystemExit(main())
