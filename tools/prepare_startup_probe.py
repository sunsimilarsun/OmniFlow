#!/usr/bin/env python3
"""Turn a disposable generated Android project into a side-by-side B4 persistent-download and media test APK.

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
PROBE_ID = "dev.omniflow.omniflow.b4probe"
PROBE_LABEL = "OmniFlow 下载测试"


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
    router_original = f'android:taskAffinity="{BASE_ID}.router"'
    router_probe = f'android:taskAffinity="{PROBE_ID}.router"'
    if router_original not in text and router_probe not in text:
        raise ValueError("Missing native Router task affinity")
    text = text.replace(router_original, router_probe)

    # B1 BrowserActivity is also an independent document task and must not
    # share the production app's affinity when the Profile probe is installed.
    browser_original = f'android:taskAffinity="{BASE_ID}.browser"'
    browser_probe = f'android:taskAffinity="{PROBE_ID}.browser"'
    if 'android:name=".BrowserActivity"' in text:
        if browser_original not in text and browser_probe not in text:
            raise ValueError("Missing native Browser task affinity")
        text = text.replace(browser_original, browser_probe)

    # Flutter's generated MainActivity may already declare an empty or custom
    # affinity. Replace its actual value rather than assuming a fixed name.
    main = re.search(r'<activity\b[^>]*android:name="\.MainActivity"[^>]*>',
                     text, flags=re.S)
    if not main:
        raise ValueError("Missing Flutter MainActivity declaration")
    old_main = main.group(0)
    workspace = f'android:taskAffinity="{PROBE_ID}.workspace"'
    if 'android:taskAffinity=' in old_main:
        new_main, count = re.subn(r'android:taskAffinity="[^"]*"',
                                  workspace, old_main)
        if count != 1:
            raise ValueError("Unexpected MainActivity task affinity")
    else:
        new_main = old_main.replace('android:name=".MainActivity"',
                                    f'android:name=".MainActivity" {workspace}', 1)
    text = text[:main.start()] + new_main + text[main.end():]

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
