#!/usr/bin/env python3
"""Remove only OmniFlow's retired AppAuth host configuration.

Called by BOTH existing bootstraps. The default is validation/dry-run; --apply
writes only after all inputs pass. Unknown redirect configurations are rejected.
This never deletes the Android host, signing files, caches or user app data.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import os
import re
import tempfile
from xml.etree import ElementTree as ET

ANDROID_NS = '{http://schemas.android.com/apk/res/android}'
RECEIVER = 'net.openid.appauth.RedirectUriReceiverActivity'
SCHEME = 'dev.omniflow.auth'
PLACEHOLDER = 'appAuthRedirectScheme'


class RetirementError(ValueError):
    pass


def clean_gradle(text: str) -> str:
    """Allow exactly the known KTS assignment; preserve unrelated configuration."""
    assignment = re.compile(
        r'(?m)^[ \t]*manifestPlaceholders\["appAuthRedirectScheme"\]'
        r'[ \t]*=[ \t]*"dev\.omniflow\.auth"[ \t]*;?[ \t]*(?:\r?\n|$)')
    # Remove only a whole block that contains exactly the known assignment.
    # Unrelated empty Android blocks are not ours to normalize.
    known_block = re.compile(
        r'(?m)^android[ \t]*\{[ \t\r\n]*defaultConfig[ \t]*\{[ \t\r\n]*'
        r'manifestPlaceholders\["appAuthRedirectScheme"\][ \t]*=[ \t]*'
        r'"dev\.omniflow\.auth"[ \t]*;?[ \t\r\n]*\}[ \t\r\n]*\}[ \t]*(?:\r?\n|$)')
    result = assignment.sub('', known_block.sub('', text))
    if PLACEHOLDER in result or SCHEME in result:
        raise RetirementError('Unrecognized OAuth Gradle configuration; no files changed')
    return result


def clean_manifest(text: str) -> str:
    if re.search(r'<!\s*(?:DOCTYPE|ENTITY)\b', text, re.I):
        raise RetirementError('Unexpected XML declarations; no files changed')
    try:
        root = ET.fromstring(text)
    except ET.ParseError as exc:
        raise RetirementError('Invalid Android Manifest; no files changed') from exc
    app = root.find('application')
    if app is None:
        raise RetirementError('Android Manifest application missing')
    matches = [el for el in app.findall('activity')
               if el.get(ANDROID_NS + 'name') == RECEIVER]
    if len(matches) > 1:
        raise RetirementError('Duplicate retired receiver; manual review required')
    if matches:
        el = matches[0]
        # We never remove an AppAuth component repurposed for another feature.
        allowed_attrs = {ANDROID_NS + 'name', ANDROID_NS + 'exported'}
        if not set(el.attrib).issubset(allowed_attrs):
            raise RetirementError('Custom AppAuth receiver attributes; preserve for review')
        if len(el) != 1 or el[0].tag != 'intent-filter':
            raise RetirementError('Unexpected AppAuth receiver shape')
        f = el[0]
        if f.attrib:
            raise RetirementError('Custom AppAuth intent-filter attributes')
        actions = []
        categories = []
        data = []
        for child in f:
            if child.tag == 'action' and set(child.attrib) == {ANDROID_NS + 'name'}:
                actions.append(child.get(ANDROID_NS + 'name'))
            elif child.tag == 'category' and set(child.attrib) == {ANDROID_NS + 'name'}:
                categories.append(child.get(ANDROID_NS + 'name'))
            elif child.tag == 'data':
                data.append(child)
            else:
                raise RetirementError('Custom AppAuth filter entries; preserve for review')
        if actions != ['android.intent.action.VIEW'] or set(categories) != {
            'android.intent.category.DEFAULT', 'android.intent.category.BROWSABLE'
        } or len(categories) != 2 or len(data) != 1:
            raise RetirementError('Unknown AppAuth filter; preserve for review')
        d = data[0]
        if not set(d.attrib).issubset({ANDROID_NS + 'scheme', ANDROID_NS + 'host'}):
            raise RetirementError('Custom AppAuth redirect; preserve for review')
        if d.get(ANDROID_NS + 'scheme') not in {SCHEME, '${appAuthRedirectScheme}'}:
            raise RetirementError('AppAuth belongs to another scheme; preserve for review')
        if d.get(ANDROID_NS + 'host') not in {None, 'oauth'}:
            raise RetirementError('AppAuth belongs to another host; preserve for review')
        # Change only this exact block. Do not reserialize the entire Manifest.
        pattern = re.compile(
            r'<activity\b(?=[^>]*\bandroid:name\s*=\s*[\'"]'
            + re.escape(RECEIVER)
            + r'[\'"])[^>]*>.*?</activity\s*>', re.S)
        text, count = pattern.subn('', text)
        if count != 1:
            raise RetirementError('Cannot safely locate exact AppAuth XML block')
    if SCHEME in text or '${appAuthRedirectScheme}' in text or RECEIVER in text:
        raise RetirementError('Unrecognized OAuth Manifest residue; preserve for review')
    ET.fromstring(text)
    return text


def _decode(raw: bytes) -> tuple[str, bytes]:
    bom = b'\xef\xbb\xbf' if raw.startswith(b'\xef\xbb\xbf') else b''
    return raw[len(bom):].decode('utf-8'), bom


def _safe_path(root: Path, relative: str) -> Path:
    p = root / relative
    current = p
    while current != root:
        if current.is_symlink():
            raise RetirementError('Symlink in generated host; preserve for review')
        current = current.parent
    return p


def planned_changes(root: Path) -> list[tuple[Path, bytes, bytes]]:
    root = root.resolve(strict=True)
    files = [('app/build.gradle.kts', clean_gradle),
             ('app/src/main/AndroidManifest.xml', clean_manifest)]
    changes = []
    for relative, clean in files:
        p = _safe_path(root, relative)
        if not p.is_file():
            raise RetirementError(f'Required generated file missing: {relative}')
        raw = p.read_bytes()
        text, bom = _decode(raw)
        new = bom + clean(text).encode('utf-8')
        if raw != new:
            changes.append((p, raw, new))
    return changes


def _write(path: Path, data: bytes) -> None:
    fd, tmp = tempfile.mkstemp(prefix=path.name + '.r00-', dir=path.parent)
    try:
        os.chmod(tmp, path.stat().st_mode & 0o777)
        with os.fdopen(fd, 'wb') as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def apply_changes(changes: list[tuple[Path, bytes, bytes]]) -> None:
    # Check all original bytes before writing. In-process failures are rolled
    # back only when the current file still equals our replacement. On process
    # interruption, rerun the idempotent cleanup; do not claim multi-file atomicity.
    for path, before, _ in changes:
        if path.is_symlink() or path.read_bytes() != before:
            raise RetirementError('Generated host changed after preflight')
    written = []
    try:
        for path, before, after in changes:
            _write(path, after)
            written.append((path, before, after))
    except BaseException:
        for path, before, after in reversed(written):
            if not path.is_symlink() and path.read_bytes() == after:
                _write(path, before)
        raise


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('android', type=Path)
    parser.add_argument('--apply', action='store_true')
    args = parser.parse_args()
    try:
        changes = planned_changes(args.android)
        if args.apply:
            apply_changes(changes)
        print(f'R00 host retirement: {len(changes)} file(s), '
              + ('applied' if args.apply else 'dry-run'))
        return 0
    except (RetirementError, OSError, UnicodeError) as exc:
        # No file contents, credentials or arbitrary exception payloads printed.
        print(f'R00 host retirement blocked ({type(exc).__name__}); '
              'review the known redirect configuration and permissions.')
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
