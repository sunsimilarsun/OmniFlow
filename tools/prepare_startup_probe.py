#!/usr/bin/env python3
"""Turn a disposable generated Android project into a side-by-side profile probe.

Used by CI only, after scripts/bootstrap.sh, never on checked-in native sources.
Namespace and Kotlin package remain dev.omniflow.omniflow. Only applicationId,
task affinities and launcher label change. Separate app storage intentionally
contains default rules; this build is for startup timing, not upgrade testing.
"""
from __future__ import annotations

import argparse
import re
from pathlib import Path

BASE_ID = "dev.omniflow.omniflow"
PROBE_ID = "dev.omniflow.omniflow.startupprobe"
PROBE_LABEL = "OmniFlow 启动测试"


def patch_gradle(text: str) -> str:
    pattern = re.compile(r'(?m)^(\s*applicationId\s*=\s*")' +
                         re.escape(BASE_ID) + r'("\s*)$')
    patched, count = pattern.subn(lambda m: m.group(1) + PROBE_ID + m.group(2),
                                  text)
    if count != 1:
        if f'applicationId = "{PROBE_ID}"' in text:
            return text
        raise ValueError("Expected one Kotlin DSL applicationId line")
    return patched


def patch_manifest(text: str) -> str:
    for suffix in ("router", "workspace"):
        original = f'android:taskAffinity="{BASE_ID}.{suffix}"'
        replacement = f'android:taskAffinity="{PROBE_ID}.{suffix}"'
        if original not in text and replacement not in text:
            raise ValueError(f"Missing task affinity: {original}")
        text = text.replace(original, replacement)

    app = re.search(r"<application\b[^>]*>", text, flags=re.S)
    if not app:
        raise ValueError("Missing application declaration")
    old_tag = app.group(0)
    if 'android:label=' in old_tag:
        new_tag, count = re.subn(r'android:label="[^"]*"', 
                                 f'android:label="{PROBE_LABEL}"', old_tag)
        if count != 1:
            raise ValueError("Unexpected application label")
    else:
        new_tag = old_tag.replace("<application", 
                                  f'<application android:label="{PROBE_LABEL}"', 1)
    return text[:app.start()] + new_tag + text[app.end():]


def main() -> None:
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--android-root", type=Path, default=Path("android"))
    args = cli.parse_args()
    app = args.android_root / "app"
    gradle = app / "build.gradle.kts"
    manifest = app / "src/main/AndroidManifest.xml"
    if not gradle.exists() or not manifest.exists():
        raise SystemExit("Run scripts/bootstrap.sh first; generated project not found")
    gradle.write_text(patch_gradle(gradle.read_text(encoding="utf-8")),
                      encoding="utf-8")
    manifest.write_text(patch_manifest(manifest.read_text(encoding="utf-8")),
                        encoding="utf-8")
    print(f"Side-by-side Profile APK: {PROBE_ID} (launcher: {PROBE_LABEL})")


if __name__ == "__main__":
    main()
