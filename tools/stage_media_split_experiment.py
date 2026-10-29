#!/usr/bin/env python3
"""Prepare a native Media Android dynamic-feature experiment from the existing
Core+Media isolated profile. Requires Flutter/Android SDK for real staging/build.

Does not claim that a signed Split APK exists; an AAB alone is NOT installable.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET


class SplitStageRejected(ValueError):
    pass


def replace_exact(text: str, before: str, after: str, description: str) -> str:
    if text.count(before) != 1:
        raise SplitStageRejected(f"Unexpected {description} build template")
    return text.replace(before, after, 1)


def transform(stage: Path) -> dict:
    """Transform a fresh :feature AAR verification host into :media dynamic feature.

    Never touch an existing distribution checkout or a previously built APK.
    """
    android = stage / "android"
    settings = android / "settings.gradle.kts"
    app_gradle = android / "app/build.gradle.kts"
    feature = android / "feature"
    media = android / "media"
    status = stage / "MODULE_STAGE_STATUS.json"
    try:
        stage_status = json.loads(status.read_text(encoding="utf-8"))
        if stage_status.get("module") != "media" or stage_status.get("dynamicSplit") is not False:
            raise SplitStageRejected("Input must be an untouched Core+Media verification host")
        if media.exists() or not feature.is_dir():
            raise SplitStageRejected("Expected an untouched :feature Android library")
        settings_text = settings.read_text(encoding="utf-8")
        app_text = app_gradle.read_text(encoding="utf-8")
        feature_text = (feature / "build.gradle.kts").read_text(encoding="utf-8")
        manifest = (feature / "src/main/AndroidManifest.xml").read_text(encoding="utf-8")
        profile_file = android / "app/src/main/assets/omniflow/module_profile.json"
        profile = json.loads(profile_file.read_text(encoding="utf-8"))
        if profile.get("profile") != "media" or profile.get("installedModules") != ["media"]:
            raise SplitStageRejected("Expected the media validation profile")
        match = re.search(r'id\("com\.android\.application"\) version "([^"]+)" apply false', settings_text)
        if match is None:
            raise SplitStageRejected("Cannot pin the dynamic-feature plugin to Android Gradle plugin")
        settings_text = replace_exact(settings_text, match.group(0),
            match.group(0) + '\n    id("com.android.dynamic-feature") version "' + match.group(1) + '" apply false',
            "AGP plugin")
        settings_text = replace_exact(settings_text, 'include(":feature")', 'include(":media")',
            "feature include")
        app_text = replace_exact(app_text, '    implementation(project(":feature"))\n', '',
            "base feature dependency")
        if app_text.count('android {') != 1:
            raise SplitStageRejected("Cannot locate unique Android app extension")
        app_text = replace_exact(app_text, 'android {', 'android {\n    dynamicFeatures += setOf(":media")',
            "dynamic feature declaration")
        feature_text = replace_exact(feature_text, 'id("com.android.library")',
            'id("com.android.dynamic-feature")', "media plugin")
        feature_text = replace_exact(feature_text, 'library_media', 'feature_media',
            "media namespace")
        feature_text = replace_exact(feature_text, '    implementation(project(":core"))',
            '    implementation(project(":app"))\n    implementation(project(":core"))',
            "media base dependency")
        # The actual split name comes from the project name :media and must be
        # independently checked with aapt/apksigner on the produced APK.
        manifest = replace_exact(manifest,
            'xmlns:android="http://schemas.android.com/apk/res/android"',
            'xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:dist="http://schemas.android.com/apk/distribution"',
            "distribution namespace")
        manifest = replace_exact(manifest,
            '  <application android:usesCleartextTraffic="true">',
            '  <dist:module dist:instant="false" dist:title="@string/omniflow_media_split_name">\n'
            '    <dist:delivery><dist:on-demand /></dist:delivery>\n'
            '    <dist:fusing dist:include="false" />\n'
            '  </dist:module>\n  <application>', "on-demand split declaration")
        ET.fromstring(manifest)
    except (OSError, json.JSONDecodeError, ET.ParseError) as exc:
        raise SplitStageRejected("Invalid generated Android profile") from exc
    # Only commit file mutations after every validation above succeeds.
    settings.write_text(settings_text, encoding="utf-8")
    app_gradle.write_text(app_text, encoding="utf-8")
    feature.rename(media)
    (media / "build.gradle.kts").write_text(feature_text, encoding="utf-8")
    (media / "src/main/AndroidManifest.xml").write_text(manifest, encoding="utf-8")
    strings = media / "src/main/res/values/omniflow_media_split_strings.xml"
    strings.parent.mkdir(parents=True, exist_ok=True)
    strings.write_text('<resources><string name="omniflow_media_split_name">媒体</string></resources>\n',
                       encoding="utf-8")
    profile_file.write_text(json.dumps({"schemaVersion": 1, "profile": "core",
        "installedModules": []}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    result = {"profile": "core_media_dynamic_experiment", "base": ":app",
        "coreLibrary": ":core", "onDemandNativeSplit": ":media",
        "coreBuiltInModules": [], "splitIdExpected": "media",
        "flutterDeferredDartIncluded": False, "aabBuilt": False, "splitApkBuilt": False,
        "splitSignedAndVerified": False, "deviceInstalled": False}
    (stage / "MEDIA_SPLIT_EXPERIMENT.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return result


def run(cmd: list[str], cwd: Path) -> None:
    try:
        completed = subprocess.run(cmd, cwd=cwd, check=False, timeout=900)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise SplitStageRejected("Required local toolchain or build step unavailable") from exc
    if completed.returncode:
        raise SplitStageRejected("Build step failed (no APK deliverable): " + cmd[0])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=Path, required=True,
                        help="New isolated output; never overwrite an existing build")
    parser.add_argument("--build-aab", action="store_true", help="Build AAB only (not an APK)")
    args = parser.parse_args(argv)
    try:
        root, output = args.root.resolve(), args.output.resolve()
        if output.exists() or output.is_symlink():
            raise SplitStageRejected("Staging output already exists: cannot overwrite")
        if shutil.which("flutter") is None:
            raise SplitStageRejected("Flutter SDK unavailable: dynamic split build NOT_RUN")
        if shutil.which("java") is None:
            raise SplitStageRejected("Java SDK unavailable: dynamic split build NOT_RUN")
        if not (root / "tools/stage_module_profile.py").is_file():
            raise SplitStageRejected("Must run against a real OmniFlow repository checkout")
        run([sys.executable, str(root / "tools/stage_module_profile.py"),
             "--root", str(root), "--module", "media", "--output", str(output)], root)
        result = transform(output)
        if args.build_aab:
            run(["flutter", "pub", "get", "--offline"], output)
            run(["flutter", "analyze", "--no-pub", "lib"], output)
            gradlew = output / "android" / ("gradlew.bat" if sys.platform == "win32" else "gradlew")
            run([str(gradlew), ":app:bundleDebug", "-Ptarget=lib/main_core.dart",
                 "--offline", "--console=plain"], output / "android")
            aab = output / "android/app/build/outputs/bundle/debug/app-debug.aab"
            if not aab.is_file() or aab.stat().st_size == 0:
                raise SplitStageRejected("Bundle build returned but expected AAB is missing")
            result["aabBuilt"] = True
            (output / "MEDIA_SPLIT_EXPERIMENT.json").write_text(
                json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except SplitStageRejected as exc:
        print("MEDIA_SPLIT_STAGE_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
