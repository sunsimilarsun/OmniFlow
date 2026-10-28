#!/usr/bin/env python3
"""Remove ONLY the exact obsolete OmniFlow-managed B05 Room/KAPT block.

Fresh Android Hosts already have no Room dependency and remain unchanged.
This never modifies unrelated Gradle declarations or application data.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import stat
import sys
import tempfile

START = "// BEGIN OMNIFLOW B05 ROOM V1 (owned by scripts/patch_content_room_host.py)"
END = "// END OMNIFLOW B05 ROOM V1"
MARK = "// OMNIFLOW B05 ROOM: Kotlin KAPT is resolved from the existing KGP"
KOTLIN_BLOCK = '''dependencies {
    implementation("androidx.room:room-runtime:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
android {
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}
kapt {
    arguments {
        arg("room.schemaLocation", file("../../native/android/content/schema/room").absolutePath)
    }
}'''
GROOVY_BLOCK = '''dependencies {
    implementation 'androidx.room:room-runtime:2.6.1'
    kapt 'androidx.room:room-compiler:2.6.1'
    testImplementation 'org.robolectric:robolectric:4.14.1'
    testImplementation 'androidx.test:core:1.6.1'
}
android {
    testOptions {
        unitTests.includeAndroidResources = true
    }
}
kapt {
    arguments {
        arg("room.schemaLocation", file("../../native/android/content/schema/room").absolutePath)
    }
}'''
UNOWNED = re.compile(
    r'androidx[.]room:|kotlin-kapt|jetbrains[.]kotlin[.]kapt|'
    r'com[.]google[.]devtools[.]ksp|room[.]schemaLocation|'
    r'OMNIFLOW B05 ROOM|BEGIN OMNIFLOW B05 ROOM|END OMNIFLOW B05 ROOM',
    re.IGNORECASE,
)


class Refused(ValueError):
    pass


def find_app(host: Path) -> Path:
    host = host.absolute()
    if host.is_symlink() or getattr(host, "is_junction", lambda: False)():
        raise Refused("Linked Android Host refused")
    candidates = [host / "app/build.gradle.kts", host / "app/build.gradle"]
    existing = [x for x in candidates if x.exists()]
    if len(existing) != 1:
        raise Refused("Expected exactly one generated app Gradle file")
    file = existing[0]
    if (file.is_symlink() or getattr(file, "is_junction", lambda: False)()
            or not file.is_file() or file.stat().st_size > 512 * 1024):
        raise Refused("Unsafe or oversized Gradle file")
    return file


def inspect(host: Path):
    file = find_app(host)
    raw = file.read_bytes()
    try:
        text = raw.decode("utf-8-sig")
    except UnicodeError as error:
        raise Refused("Gradle must be UTF-8") from error
    if "\x00" in text:
        raise Refused("Binary Gradle input refused")
    normalized = text.replace("\r\n", "\n")
    kts = file.suffix == ".kts"
    block = KOTLIN_BLOCK if kts else GROOVY_BLOCK
    plugin = ('    id("kotlin-kapt") ' if kts else "    id 'kotlin-kapt' ") + MARK
    markers = [START in normalized, END in normalized, MARK in normalized]
    if any(markers):
        if not all(markers) or normalized.count(START) != 1 or normalized.count(END) != 1:
            raise Refused("Incomplete managed Room declaration")
        original = START + "\n" + block + "\n" + END + "\n"
        if normalized.count(original) != 1 or normalized.count(plugin + "\n") != 1:
            raise Refused("Modified managed Room block; review changes manually")
        normalized = normalized.replace(original, "", 1).replace(plugin + "\n", "", 1)
    if UNOWNED.search(normalized):
        raise Refused("Unowned Room/KAPT configuration must be reviewed")
    after_text = normalized.replace("\n", "\r\n") if b"\r\n" in raw else normalized
    bom = b"\xef\xbb\xbf" if raw.startswith(b"\xef\xbb\xbf") else b""
    after = bom + after_text.encode("utf-8")
    return file, raw, after


def apply(host: Path) -> bool:
    file, original, target = inspect(host)
    if original == target:
        return False
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(
            "wb", dir=file.parent, prefix=".omniflow-no-room-", delete=False,
        ) as stream:
            tmp = Path(stream.name)
            stream.write(target)
            stream.flush()
            os.fsync(stream.fileno())
        if file.read_bytes() != original:
            raise Refused("Gradle changed during preflight")
        os.chmod(tmp, stat.S_IMODE(file.stat().st_mode))
        os.replace(tmp, file)
        tmp = None
        return True
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("android", type=Path)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--apply", action="store_true")
    group.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        if args.apply:
            changed = apply(args.android)
        else:
            _, before, after = inspect(args.android)
            changed = before != after
        print(json.dumps({"room_enabled": False, "changed": changed,
                          "mode": "apply" if args.apply else "check"}))
        return 3 if args.check and changed else 0
    except (Refused, OSError) as error:
        print("REFUSED: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
