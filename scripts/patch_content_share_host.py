#!/usr/bin/env python3
"""Idempotent, fail-closed content Sharesheet target for both generated Android Hosts.

Does not remove Router's existing SEND handling, trigger startup initialization,
or grant read permissions for external URIs.
"""
from __future__ import annotations

from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
NAME = ".ContentShareActivity"
FRAGMENT = """        <activity
            android:name=".ContentShareActivity"
            android:exported="true"
            android:label="保存到 OmniFlow 内容库"
            android:theme="@style/OmniFlowBrowserTheme"
            android:excludeFromRecents="true">
            <intent-filter android:label="保存到 OmniFlow 内容库">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
"""


def verify(xml: str) -> bool:
    root = ET.fromstring(xml)
    application = root.find("application")
    if application is None:
        raise ValueError("Missing application element")
    targets = [a for a in application.findall("activity")
               if a.get(ANDROID + "name") == NAME]
    if len(targets) > 1:
        raise ValueError("Duplicate content share activities")
    if not targets:
        return False
    target = targets[0]
    if (target.get(ANDROID + "exported") != "true"
            or target.get(ANDROID + "excludeFromRecents") != "true"
            or target.get(ANDROID + "theme") != "@style/OmniFlowBrowserTheme"):
        raise ValueError("Unsafe existing content share declaration")
    filters = target.findall("intent-filter")
    if len(filters) != 1:
        raise ValueError("Unexpected content share intent filters")
    child = filters[0]
    if ({a.get(ANDROID + "name") for a in child.findall("action")}
            != {"android.intent.action.SEND"}
            or {c.get(ANDROID + "name") for c in child.findall("category")}
            != {"android.intent.category.DEFAULT"}
            or {d.get(ANDROID + "mimeType") for d in child.findall("data")}
            != {"text/plain"}):
        raise ValueError("Unsafe content share intent filter")
    return True


def patch(path: Path) -> bool:
    text = path.read_text(encoding="utf-8")
    if verify(text):
        return False
    if text.count("</application>") != 1:
        raise ValueError("Expected exactly one closing application tag")
    updated = text.replace("</application>", FRAGMENT + "    </application>", 1)
    if not verify(updated):
        raise ValueError("Share activity registration failed")
    path.write_text(updated, encoding="utf-8")
    return True


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: patch_content_share_host.py AndroidManifest.xml")
    try:
        changed = patch(Path(sys.argv[1]))
    except (ValueError, ET.ParseError, OSError, UnicodeError) as exc:
        print("REFUSED: " + str(exc), file=sys.stderr)
        raise SystemExit(2) from exc
    print("Content Sharesheet manifest: " + ("registered" if changed else "already valid"))
