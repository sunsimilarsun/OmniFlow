#!/usr/bin/env python3
"""Patch only B09 Action Hub manifest declarations in a generated Android Host."""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import sys

PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"
INSERT = "android.intent.action.INSERT"

PROCESS_FILTER = """
            <intent-filter>
                <action android:name="android.intent.action.PROCESS_TEXT" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>"""

QUERY_INTENT = """
        <intent>
            <action android:name="android.intent.action.INSERT" />
            <data android:mimeType="vnd.android.cursor.dir/event" />
        </intent>"""


class Refused(ValueError):
    pass


def inspect(raw: str) -> tuple[bool, list[str]]:
    issues: list[str] = []
    activity = re.search(
        r'(<activity\b[^>]*android:name="(?:\.MainActivity|'
        r'dev\.omniflow\.omniflow\.MainActivity)"[^>]*>)(.*?)(</activity>)',
        raw,
        flags=re.S,
    )
    if activity is None:
        raise Refused("Flutter MainActivity block not found")
    opening, body = activity.group(1), activity.group(2)
    if 'android:exported="true"' not in opening:
        issues.append("MainActivity must be exported for ACTION_PROCESS_TEXT")
    if PROCESS_TEXT not in body:
        issues.append("ACTION_PROCESS_TEXT filter missing")
    if not re.search(
        r'<queries\b[^>]*>.*?<intent\b[^>]*>.*?'
        r'android:name="android\.intent\.action\.INSERT".*?'
        r'android:mimeType="vnd\.android\.cursor\.dir/event".*?'
        r'</intent>.*?</queries>',
        raw,
        flags=re.S,
    ):
        issues.append("calendar ACTION_INSERT package-visibility query missing")
    return not issues, issues


def apply_patch(raw: str) -> str:
    activity = re.search(
        r'(<activity\b[^>]*android:name="(?:\.MainActivity|'
        r'dev\.omniflow\.omniflow\.MainActivity)"[^>]*>)(.*?)(</activity>)',
        raw,
        flags=re.S,
    )
    if activity is None:
        raise Refused("Flutter MainActivity block not found")
    opening, body, closing = activity.groups()
    if 'android:exported="false"' in opening:
        opening = opening.replace(
            'android:exported="false"', 'android:exported="true"', 1
        )
    elif 'android:exported=' not in opening:
        opening = opening[:-1] + ' android:exported="true">'

    if PROCESS_TEXT not in body:
        body += PROCESS_FILTER
    raw = raw[: activity.start()] + opening + body + closing + raw[activity.end() :]

    has_insert_query = re.search(
        r'<queries\b[^>]*>.*?<intent\b[^>]*>.*?'
        r'android:name="android\.intent\.action\.INSERT".*?'
        r'android:mimeType="vnd\.android\.cursor\.dir/event".*?'
        r'</intent>.*?</queries>',
        raw,
        flags=re.S,
    )
    if not has_insert_query:
        query = re.search(r'(<queries\b[^>]*>)(.*?)(</queries>)', raw, flags=re.S)
        if query is not None:
            raw = (
                raw[: query.start()]
                + query.group(1)
                + query.group(2)
                + QUERY_INTENT
                + query.group(3)
                + raw[query.end() :]
            )
        else:
            application = re.search(r'\n\s*<application\b', raw)
            if application is None:
                raise Refused("Android application element not found")
            block = (
                "\n    <queries>"
                + QUERY_INTENT
                + "\n    </queries>\n"
            )
            raw = raw[: application.start()] + block + raw[application.start() :]

    ok, issues = inspect(raw)
    if not ok:
        raise Refused("; ".join(issues))
    return raw


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        raw = args.manifest.read_text(encoding="utf-8")
        ok, issues = inspect(raw)
        if args.apply:
            patched = apply_patch(raw)
            if patched != raw:
                args.manifest.write_text(patched, encoding="utf-8")
            return 0
        if ok:
            return 0
        for issue in issues:
            print(issue, file=sys.stderr)
        return 3
    except (OSError, UnicodeError, Refused) as error:
        print(f"Action Host manifest patch refused: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
