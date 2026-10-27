#!/usr/bin/env python3
"""MEDIA-A2 private Player/PiP + MediaSessionService Host integration.

This patch is shared by Bash and PowerShell bootstrap paths. It is additive and
fail-closed: existing unsafe declarations are rejected instead of relaxed.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import shutil
import tempfile
import xml.etree.ElementTree as ET

NS = '{http://schemas.android.com/apk/res/android}'
PLAYER = '.MediaPlayerActivity'
RECEIVER = '.PlayerPipActionReceiver'
SESSION_SERVICE = '.MediaPlaybackService'
SESSION_ACTION = 'androidx.media3.session.MediaSessionService'
FOREGROUND_PERMISSION = 'android.permission.FOREGROUND_SERVICE'
MEDIA_PERMISSION = 'android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK'
WAKE_PERMISSION = 'android.permission.WAKE_LOCK'
CONFIG = ('orientation', 'screenSize', 'smallestScreenSize', 'screenLayout')
MEDIA3_VERSION = '1.9.4'


def _matches(name: str, suffix: str) -> bool:
    return name in (suffix, 'dev.omniflow.omniflow' + suffix)


def rewrite(text: str) -> str:
    if '<!DOCTYPE' in text.upper() or '<!ENTITY' in text.upper():
        raise ValueError('Manifest DTD/entities are not accepted')
    root = ET.fromstring(text)
    apps = root.findall('application')
    if root.tag != 'manifest' or len(apps) != 1:
        raise ValueError('Expected one application')
    app = apps[0]

    players = [x for x in app.findall('activity') if _matches(x.get(NS+'name',''), PLAYER)]
    if len(players) != 1:
        raise ValueError('Expected one existing private player')
    player = players[0]
    if player.get(NS+'exported') != 'false' or player.findall('intent-filter'):
        raise ValueError('Unsafe player declaration; refusing to relax protection')
    if player.get(NS+'supportsPictureInPicture') not in (None, 'true', 'false'):
        raise ValueError('Unexpected PiP expression; review manually')

    receivers = [x for x in app.findall('receiver') if _matches(x.get(NS+'name',''), RECEIVER)]
    if len(receivers) > 1 or receivers and (
        receivers[0].get(NS+'exported') != 'false' or receivers[0].findall('intent-filter')
    ):
        raise ValueError('Unsafe PiP action receiver')

    services = [x for x in app.findall('service') if _matches(x.get(NS+'name',''), SESSION_SERVICE)]
    if len(services) > 1:
        raise ValueError('Expected at most one media playback service')
    if services:
        service = services[0]
        if service.get(NS+'exported') != 'false':
            raise ValueError('Media playback service must stay private')
        kinds = set(filter(None, service.get(NS+'foregroundServiceType','').split('|')))
        if 'mediaPlayback' not in kinds:
            raise ValueError('Media playback service lacks mediaPlayback foreground type')
        actions = [
            a.get(NS+'name','')
            for f in service.findall('intent-filter')
            for a in f.findall('action')
        ]
        if actions.count(SESSION_ACTION) != 1:
            raise ValueError('MediaSessionService intent filter is incomplete')

    permissions = [
        p.get(NS+'name','') for p in root.findall('uses-permission')
    ]
    for permission in (FOREGROUND_PERMISSION, MEDIA_PERMISSION, WAKE_PERMISSION):
        if permissions.count(permission) > 1:
            raise ValueError('Duplicate media playback permission: ' + permission)

    pattern = r'<activity\b[^>]*android:name="(?:dev\.omniflow\.omniflow)?\.MediaPlayerActivity"[^>]*>'
    found = list(re.finditer(pattern, text, re.S))
    if len(found) != 1:
        raise ValueError('Unexpected player XML syntax; not rewritten')
    tag = found[0].group()

    def attr(raw: str, key: str, value: str) -> str:
        token = 'android:' + key
        pat = re.compile(r'\b' + re.escape(token) + r'="[^"]*"')
        new = token + '="' + value + '"'
        if len(pat.findall(raw)) > 1:
            raise ValueError('Duplicate attribute')
        if pat.search(raw):
            return pat.sub(lambda _: new, raw, 1)
        close = '/>' if raw.endswith('/>') else '>'
        return raw[:-len(close)].rstrip() + '\n            ' + new + ' ' + close

    modes = [x for x in player.get(NS+'configChanges','').split('|') if x]
    for name in CONFIG:
        if name not in modes:
            modes.append(name)
    tag = attr(attr(tag, 'supportsPictureInPicture', 'true'), 'configChanges', '|'.join(modes))
    output = text[:found[0].start()] + tag + text[found[0].end():]

    if not receivers:
        output = output.replace(
            '</application>',
            '        <receiver android:name=".PlayerPipActionReceiver" android:exported="false" />\n'
            '    </application>',
            1,
        )

    for permission in (FOREGROUND_PERMISSION, MEDIA_PERMISSION, WAKE_PERMISSION):
        if permission not in permissions:
            output = output.replace(
                '<application',
                f'    <uses-permission android:name="{permission}" />\n    <application',
                1,
            )

    if not services:
        declaration = (
            '        <service\n'
            '            android:name=".MediaPlaybackService"\n'
            '            android:exported="false"\n'
            '            android:foregroundServiceType="mediaPlayback">\n'
            '            <intent-filter>\n'
            f'                <action android:name="{SESSION_ACTION}" />\n'
            '            </intent-filter>\n'
            '        </service>\n'
        )
        output = output.replace('</application>', declaration + '    </application>', 1)

    # Re-parse final text so an accidental malformed edit never gets written.
    final = ET.fromstring(output)
    final_app = final.find('application')
    assert final_app is not None
    final_services = [
        x for x in final_app.findall('service')
        if _matches(x.get(NS+'name',''), SESSION_SERVICE)
    ]
    if len(final_services) != 1:
        raise ValueError('Media playback service insertion failed')
    return output


def _atomic_write(path: Path, data: bytes) -> None:
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, prefix=path.name+'.media-', delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        if temporary is not None and temporary.exists():
            temporary.unlink()


def sync_source(manifest: Path, apply: bool) -> bool:
    project = Path(__file__).resolve().parents[1]
    source = project / 'native/android/MediaPlaybackService.kt'
    if not source.is_file():
        raise ValueError('MediaPlaybackService source is missing')
    target = manifest.parent / 'kotlin/dev/omniflow/omniflow/MediaPlaybackService.kt'
    wanted = source.read_bytes()
    current = target.read_bytes() if target.is_file() else None
    if current == wanted:
        return False
    if apply:
        target.parent.mkdir(parents=True, exist_ok=True)
        _atomic_write(target, wanted)
    return True


def patch_gradle(manifest: Path, apply: bool) -> bool:
    android_root = manifest.parents[3]
    gradle = android_root / 'app/build.gradle.kts'
    if not gradle.is_file():
        raise ValueError('Android app Gradle file is missing')
    text = gradle.read_text(encoding='utf-8')
    artifact = f'androidx.media3:media3-session:{MEDIA3_VERSION}'
    if artifact in text:
        return False
    updated = text.rstrip() + (
        '\n\ndependencies {\n'
        f'    implementation("{artifact}")\n'
        '}\n'
    )
    if apply:
        _atomic_write(gradle, updated.encode('utf-8'))
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--apply', action='store_true')
    args = parser.parse_args()
    path = args.manifest
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 1024 * 1024:
        raise SystemExit('Invalid manifest path/size')

    raw = path.read_bytes()
    text = raw.decode('utf-8')
    new = rewrite(text)
    manifest_changed = new != text
    source_changed = sync_source(path, args.apply)
    gradle_changed = patch_gradle(path, args.apply)

    if args.apply and manifest_changed:
        _atomic_write(path, new.encode('utf-8'))

    changed = manifest_changed or source_changed or gradle_changed
    if changed and not args.apply:
        print('MEDIA-A2 player/session Host requires update (read-only)')
    elif changed:
        print('MEDIA-A2 private Player/PiP + MediaSessionService Host updated')
    else:
        print('MEDIA-A2 player/session Host already current')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
