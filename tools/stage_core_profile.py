#!/usr/bin/env python3
"""Stage an isolated Core-only Flutter/Android build.

No optional source file is copied into the new project. Extraction is gated on
the current source dependency audit; it cannot manufacture a successful APK.
Use --preflight to inspect blockers without requiring Flutter/Android SDK.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

from module_boundary_guard import BoundaryError, load, report
from module_build_profile import ProfileRejected, load_profile, write_asset

ANDROID_PACKAGE = "dev.omniflow.omniflow"
ANDROID_DIR = "android/app/src/main"
NATIVE_TARGET = "kotlin/dev/omniflow/omniflow"
CORE_RESOURCES = (
    "native/android/res/xml/omniflow_accessibility_service.xml",
    "native/android/res/values/omniflow_accessibility_strings.xml",
    "native/android/res/values/omniflow_glass_theme.xml",
)


class CoreStageRejected(ValueError):
    pass


def plan(root: Path) -> dict:
    catalog, owners = load(root)
    compiled = report(root, catalog, owners, {"core"})
    core = sorted(path for path, owner in owners.items() if owner == "core")
    if "lib/main_core.dart" not in core:
        raise CoreStageRejected("Core-only Flutter target is unowned")
    if "native/android/MainActivity.kt" not in core:
        raise CoreStageRejected("Core native entry is unowned")
    if "native/android/RouterEntryActivity.kt" not in core:
        raise CoreStageRejected("Core Router entry is unowned")
    for resource in CORE_RESOURCES:
        file = root / resource
        if not file.is_file() or file.is_symlink():
            raise CoreStageRejected("Missing or unsafe Core resource: " + resource)
    profile = load_profile(root, "core")
    return {
        "profile": "core",
        "flutterTarget": "lib/main_core.dart",
        "coreSourceCount": len(core),
        "sourcePaths": core,
        "excludedModuleSources": len(owners) - len(core),
        "installedModules": profile["installedModules"],
        "referenceBlockers": compiled["sourceProfileBlockers"],
        "compileValidated": False,
        "apkGenerated": False,
    }


def patch_manifest(path: Path) -> None:
    # Only touches a fresh flutter-create host inside our private staging dir.
    text = path.read_text(encoding="utf-8")
    import re
    pattern = re.compile(
        r'<activity\b[^>]*android:name="\.MainActivity"[^>]*>.*?</activity>',
        re.DOTALL,
    )
    matches = list(pattern.finditer(text))
    if len(matches) != 1:
        raise CoreStageRejected("Expected one generated Flutter Activity")
    old = matches[0].group(0)
    if old.count("android.intent.category.LAUNCHER") != 1:
        raise CoreStageRejected("Unexpected Flutter launcher filters")
    launcher = re.compile(
        r'<intent-filter\b[^>]*>.*?android.intent.category.LAUNCHER.*?</intent-filter>',
        re.DOTALL,
    )
    replaced, count = launcher.subn("", old)
    if count != 1 or 'android:exported="true"' not in replaced:
        raise CoreStageRejected("Generated MainActivity is not safe to rewrite")
    replaced = replaced.replace('android:exported="true"', 'android:exported="false"', 1)
    text = text[:matches[0].start()] + replaced + text[matches[0].end():]
    if ".RouterEntryActivity" in text:
        raise CoreStageRejected("Generated host unexpectedly already contains Router")
    router = """        <activity
            android:name=".RouterEntryActivity"
            android:exported="true"
            android:theme="@style/OmniFlowRouterTheme"
            android:launchMode="singleTask"
            android:taskAffinity="dev.omniflow.omniflow.router"
            android:excludeFromRecents="true"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="http" />
                <data android:scheme="https" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.PROCESS_TEXT" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
"""
    service = """        <service
            android:name=".OmniFlowAccessibilityService"
            android:label="@string/omniflow_accessibility_label"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data android:name="android.accessibilityservice"
                android:resource="@xml/omniflow_accessibility_service" />
        </service>
"""
    if text.count("</application>") != 1:
        raise CoreStageRejected("Unexpected application tag structure")
    text = text.replace("</application>", router + service + "</application>", 1)
    permissions = """    <uses-permission android:name="android.permission.READ_CONTACTS" />
    <uses-permission android:name="android.permission.READ_CALENDAR" />
"""
    if text.count("<application") != 1:
        raise CoreStageRejected("Unexpected application opening")
    text = text.replace("<application", permissions + "    <application", 1)
    path.write_text(text, encoding="utf-8")


def stage(root: Path, destination: Path, *, flutter: str = "flutter") -> dict:
    plan_data = plan(root)
    if plan_data["referenceBlockers"]:
        raise CoreStageRejected(
            "Core source dependency closure has " +
            str(len(plan_data["referenceBlockers"])) +
            " cross-module reference groups; fix before staging a build")
    if destination.exists() or destination.is_symlink():
        raise CoreStageRejected("Core stage output already exists; no overwrite")
    resolved = destination.resolve()
    build_root = root.resolve() / "build"
    if root.resolve() in resolved.parents and not (
        resolved == build_root or build_root in resolved.parents
    ):
        raise CoreStageRejected("Core build output must be under build/ or outside the source checkout")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix=".omniflow-core-", dir=destination.parent))
    try:
        completed = subprocess.run([
            flutter, "create", "--no-pub", "--platforms=android",
            "--org", "dev.omniflow", "--project-name", "omniflow",
            str(temporary),
        ], text=True, capture_output=True, timeout=180)
        if completed.returncode:
            raise CoreStageRejected("flutter create failed: " +
                                    completed.stderr[-500:])
        # Generated starter lib/main.dart is intentionally NOT shipped.
        shutil.rmtree(temporary / "lib")
        for rel in plan_data["sourcePaths"]:
            original = root / rel
            if rel.startswith("lib/"):
                target = temporary / rel
            elif rel.startswith("native/android/"):
                suffix = rel.removeprefix("native/android/")
                target = temporary / ANDROID_DIR / NATIVE_TARGET / suffix
            else:
                raise CoreStageRejected("Unexpected Core source path")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(original, target)
        for rel in CORE_RESOURCES:
            suffix = rel.removeprefix("native/android/res/")
            target = temporary / ANDROID_DIR / "res" / suffix
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(root / rel, target)

        # Existing repository version, without broad third-party dependencies.
        pubspec = (root / "pubspec.yaml").read_text(encoding="utf-8")
        version = re.search(r"^version:\s*([0-9][^\s]*)\s*$", pubspec, re.M)
        if version is None:
            raise CoreStageRejected("Original pubspec version is missing")
        (temporary / "pubspec.yaml").write_text(
            "name: omniflow\n"
            "description: OmniFlow isolated Core-only candidate\n"
            "publish_to: none\n"
            "version: " + version.group(1) + "\n"
            "environment:\n  sdk: '>=3.9.0 <4.0.0'\n"
            "dependencies:\n  flutter:\n    sdk: flutter\n"
            "flutter:\n  uses-material-design: true\n",
            encoding="utf-8",
        )
        patch_manifest(temporary / ANDROID_DIR / "AndroidManifest.xml")
        write_asset(
            temporary / ANDROID_DIR / "assets/omniflow/module_profile.json",
            load_profile(root, "core"),
        )
        (temporary / "CORE_STAGE_STATUS.json").write_text(json.dumps({
            "schemaVersion": 1,
            "profile": "core",
            "sourceCount": plan_data["coreSourceCount"],
            "excludedSources": plan_data["excludedModuleSources"],
            "flutterTarget": plan_data["flutterTarget"],
            "androidGradleCompiled": False,
            "apkGenerated": False,
        }, indent=2) + "\n", encoding="utf-8")
        temporary.rename(destination)
        return plan_data
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--preflight", action="store_true")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--flutter", default="flutter")
    args = parser.parse_args()
    try:
        root = args.root.resolve()
        if args.preflight:
            data = plan(root)
            print(json.dumps(data, ensure_ascii=False, indent=2))
            return 3 if data["referenceBlockers"] else 0
        if args.output is None:
            raise CoreStageRejected("--output is required unless --preflight")
        stage(root, args.output.absolute(), flutter=args.flutter)
        print("Core-only project staged; run Flutter/Gradle tests before using an APK")
        return 0
    except (CoreStageRejected, BoundaryError, ProfileRejected, OSError,
            subprocess.TimeoutExpired) as exc:
        print("CORE_STAGE_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
