#!/usr/bin/env python3
"""Idempotently register private R3 Todo alarm receiver after both Android Host bootstraps.

Does not modify launcher intent filters, MainActivity exported status or prior receivers.
No permission is granted automatically. SCHEDULE_EXACT_ALARM is optional at runtime.
"""
from pathlib import Path
import re
import sys

manifest = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(
    "android/app/src/main/AndroidManifest.xml"
)
xml = manifest.read_text(encoding="utf-8")
if xml.count("<application") != 1 or xml.count("</application>") != 1:
    raise SystemExit("Missing or ambiguous application element")

permission = "android.permission.SCHEDULE_EXACT_ALARM"
if permission not in xml:
    xml = xml.replace("<application",
        '    <uses-permission android:name="' + permission + '" />\n    <application', 1)

receiver = '''        <receiver
            android:name=".TodoAlarmReceiver"
            android:enabled="true"
            android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            </intent-filter>
        </receiver>
'''
pattern = re.compile(r'<receiver\b[^>]*android:name="\.TodoAlarmReceiver"[^>]*>.*?</receiver>', re.S)
matches = pattern.findall(xml)
if len(matches) > 1:
    raise SystemExit("Duplicate TodoAlarmReceiver declarations")
if not matches:
    xml = xml.replace("</application>", receiver + "    </application>", 1)
else:
    block = matches[0]
    required = (
        'android:exported="false"',
        'android:enabled="true"',
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
        "android.intent.action.MY_PACKAGE_REPLACED",
    )
    if any(item not in block for item in required):
        raise SystemExit("Unexpected TodoAlarmReceiver; refusing unsafe migration")

manifest.write_text(xml, encoding="utf-8")
print("R3 TodoAlarmReceiver registered; reminder permissions remain user-controlled")
