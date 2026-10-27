#!/usr/bin/env python3
"""Conservatively patch a Flutter-generated Android Host for B05 Room 2.6.1/KAPT.

Default is read-only. --apply writes app/build.gradle(.kts) atomically. Supports
Kotlin/Groovy Flutter legacy KGP on AGP 8.x; fails closed on unresolved/unknown
plugin declarations or unowned Room/KAPT changes. NEVER upgrades Gradle, Kotlin,
AGP, SDK, Java or the user's existing dependencies.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import sys
import tempfile

ROOM_VERSION = "2.6.1"  # Room 2.x supports KAPT, AGP 8 and minSdk below 23.
BLOCK_START = "// BEGIN OMNIFLOW B05 ROOM V1 (owned by scripts/patch_content_room_host.py)"
BLOCK_END = "// END OMNIFLOW B05 ROOM V1"
PLUGIN_MARK = "// OMNIFLOW B05 ROOM: Kotlin KAPT is resolved from the existing KGP"
KOTLIN_DEPS = '''dependencies {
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
GROOVY_DEPS = '''dependencies {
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
VERSION = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(?:[-.][A-Za-z0-9]+)*$")


class Refused(Exception):
    pass


def safe_file(root: Path, path: str) -> Path:
    target = root
    for part in path.split("/"):
        target = target / part
        if target.is_symlink() or getattr(target, "is_junction", lambda: False)():
            raise Refused("linked Gradle path refused")
    if not target.is_file() or target.stat().st_size > 512 * 1024:
        raise Refused("Host Gradle file is missing or unsupported: " + path)
    return target


def inspect(host: Path) -> tuple[Path, bytes, bytes, dict]:
    root = host.absolute()
    if root.is_symlink():
        raise Refused("linked Host refused")
    settings = None
    app = None
    for suffix in (".kts", ""):
        setting_path = root / ("settings.gradle" + suffix)
        app_path = root / ("app/build.gradle" + suffix)
        if setting_path.exists() or app_path.exists():
            if not setting_path.exists() or not app_path.exists():
                raise Refused("mixed/partial Gradle DSL refused")
            if settings is not None:
                raise Refused("two Gradle DSL configurations refused")
            settings = safe_file(root, "settings.gradle" + suffix)
            app = safe_file(root, "app/build.gradle" + suffix)
    if settings is None or app is None:
        raise Refused("generate Android Host first")
    raw = app.read_bytes()
    bom = b"\xef\xbb\xbf" if raw.startswith(b"\xef\xbb\xbf") else b""
    try:
        text = raw.decode("utf-8-sig").replace("\r\n", "\n")
        settings_text = settings.read_text(encoding="utf-8-sig")
    except UnicodeError as exc:
        raise Refused("Gradle must be UTF-8") from exc
    if "\x00" in text or "\x00" in settings_text:
        raise Refused("binary Gradle config refused")
    kts = app.name.endswith(".kts")
    if kts:
        agp = re.findall(r'''id\(\s*["']com\.android\.application["']\s*\)\s+version\s+["']([^"']+)["']''', settings_text)
        kotlin = re.findall(r'''id\(\s*["']org\.jetbrains\.kotlin\.android["']\s*\)\s+version\s+["']([^"']+)["']''', settings_text)
        plugin_anchor = re.search(r'''(?m)^\s*id\(["']kotlin-android["']\)\s*$''', text)
        if plugin_anchor is None:
            plugin_anchor = re.search(r'''(?m)^\s*id\(["']org\.jetbrains\.kotlin\.android["']\)\s*$''', text)
        addition = '    id("kotlin-kapt") ' + PLUGIN_MARK
        deps = KOTLIN_DEPS
    else:
        agp = re.findall(r'''id\s+["']com\.android\.application["']\s+version\s+["']([^"']+)["']''', settings_text)
        kotlin = re.findall(r'''id\s+["']org\.jetbrains\.kotlin\.android["']\s+version\s+["']([^"']+)["']''', settings_text)
        plugin_anchor = re.search(r'''(?m)^\s*id\s+["'](?:kotlin-android|org\.jetbrains\.kotlin\.android)["']\s*$''', text)
        addition = "    id 'kotlin-kapt' " + PLUGIN_MARK
        deps = GROOVY_DEPS
    if (len(agp) != 1 or len(kotlin) != 1 or not VERSION.fullmatch(agp[0])
            or not VERSION.fullmatch(kotlin[0])):
        raise Refused("unresolved or ambiguous AGP/Kotlin version; do not guess")
    if not agp[0].startswith("8.") or not (kotlin[0].startswith("1.9.") or kotlin[0].startswith("2.")):
        raise Refused("Room/KAPT patch supports only verified AGP 8 / Kotlin 1.9 or 2.x Host")
    if plugin_anchor is None or not re.search(r"(?m)^\s*plugins\s*\{", text):
        raise Refused("unrecognized Kotlin Gradle plugin block")
    managed = BLOCK_START + "\n" + deps + "\n" + BLOCK_END
    already = BLOCK_START in text or BLOCK_END in text or PLUGIN_MARK in text
    if already:
        if text.count(BLOCK_START) != 1 or text.count(BLOCK_END) != 1 or text.count(PLUGIN_MARK) != 1:
            raise Refused("partial or duplicate managed Room configuration")
        if text.count(managed) != 1 or addition.strip() not in text:
            raise Refused("managed Room configuration was edited; manual review required")
        result = raw
    else:
        if re.search(r"(?i)(androidx\.room:|kotlin-kapt|org\.jetbrains\.kotlin\.kapt|com\.google\.devtools\.ksp|room\.schemaLocation)", text):
            raise Refused("unowned Room/KAPT/KSP configuration; preserve user's changes")
        # Add plugin in the pre-existing plugins block, WITHOUT changing its versions.
        line_end = text.find("\n", plugin_anchor.end())
        if line_end < 0:
            raise Refused("Gradle plugin declaration is malformed")
        text = text[:line_end + 1] + addition + "\n" + text[line_end + 1:]
        text = text.rstrip("\r\n") + "\n\n" + managed + "\n"
        if b"\r\n" in raw:
            text = text.replace("\n", "\r\n")
        result = bom + text.encode("utf-8")
    return app, raw, result, {"dsl": "kotlin" if kts else "groovy",
                               "agp": agp[0], "kotlin": kotlin[0],
                               "room": ROOM_VERSION, "processor": "kapt",
                               "changed": result != raw}


def apply(host: Path) -> dict:
    app, before, after, report = inspect(host)
    if before == after:
        return report
    temp_name = None
    try:
        with tempfile.NamedTemporaryFile("wb", dir=app.parent,
                                         prefix=".content-gradle-", delete=False) as fp:
            temp_name = fp.name
            fp.write(after)
            fp.flush()
            os.fsync(fp.fileno())
        if app.read_bytes() != before:
            raise Refused("Host Gradle changed while patching")
        os.chmod(temp_name, app.stat().st_mode)
        os.replace(temp_name, app)
        temp_name = None
        return report
    finally:
        if temp_name is not None:
            os.unlink(temp_name)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("android", type=Path, help="existing generated android/ Host")
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    if args.apply and args.check:
        parser.error("--apply and --check are exclusive")
    try:
        info = apply(args.android) if args.apply else inspect(args.android)[3]
        print(json.dumps({"schemaVersion": 1, **info, "mode": "apply" if args.apply else "plan"}))
        return 3 if args.check and info["changed"] else 0
    except (Refused, OSError, UnicodeError) as exc:
        print("REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
