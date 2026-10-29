#!/usr/bin/env python3
"""Stage one Core-only Flutter base and functional native Android feature splits.

Uses existing source ownership, public Core ABI and native Activities. Modules
whose UI requires Dart are rejected until a deferred Dart loader exists.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import sys
import xml.etree.ElementTree as ET

from module_boundary_guard import load, report
from stage_module_profile import generate as generate_profile, library_gradle
from stage_core_profile import CoreStageRejected

NATIVE_MODULES = ("media", "browser", "home")
A = "{http://schemas.android.com/apk/res/android}"
D = "{http://schemas.android.com/apk/distribution}"
ET.register_namespace("android", A[1:-1])
ET.register_namespace("dist", D[1:-1])


def plan(root: Path, modules: list[str]) -> dict:
    if not modules or len(set(modules)) != len(modules):
        raise CoreStageRejected("Select at least one unique native module")
    unsupported = sorted(set(modules) - set(NATIVE_MODULES))
    if unsupported:
        raise CoreStageRejected("Deferred Dart payload/loader not implemented for: " + ", ".join(unsupported))
    catalog, owners = load(root)
    for module in modules:
        audit = report(root, catalog, owners, {"core", module})
        if audit["sourceProfileBlockers"]:
            raise CoreStageRejected("Cross-module implementation dependency: " + module)
    return {"schemaVersion": 1, "baseProfile": "core", "flutterTarget": "lib/main_core.dart",
            "installedModules": [], "nativeSplits": modules,
            "sharedBaseLibraries": (["okhttp"] if {"media", "browser"} <= set(modules) else []) +
                                  (["guava"] if "media" in modules else []),
            "configurationSplits": False, "deferredDartIncluded": False,
            "buildVerified": False, "deviceVerified": False}


def generate(root: Path, output: Path, modules: list[str]) -> dict:
    result = plan(root, modules)
    generate_profile(root, output, "core")
    android = output / "android"
    settings = android / "settings.gradle.kts"
    text = settings.read_text(encoding="utf-8")
    agp = re.search(r'id\("com.android.application"\) version "([^"]+)"', text).group(1)
    # All Android plugin IDs use the same already installed AGP implementation.
    # This also avoids requiring a separately cached dynamic-feature marker POM.
    text = text.replace("pluginManagement {", '''pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.android.dynamic-feature") {
                useModule("com.android.tools.build:gradle:${requested.version}")
            }
        }
    }''', 1)
    text = text.replace('id("com.android.application") version',
        'id("com.android.dynamic-feature") version "' + agp + '" apply false\n    id("com.android.application") version', 1)
    text += "\n" + "".join('include(":' + m + '")\n' for m in modules)
    settings.write_text(text, encoding="utf-8")
    app_gradle = android / "app/build.gradle.kts"
    text = app_gradle.read_text(encoding="utf-8").replace("android {", '''android {
    dynamicFeatures += setOf(''' + ", ".join('\":' + m + '\"' for m in modules) + ''')
    // Each module is one self-contained split accepted by the current picker.
    // Keep all supported ABIs/resources in Core; no device config APK is omitted.
    bundle {
        abi { enableSplit = false }
        density { enableSplit = false }
        language { enableSplit = false }
    }
''', 1)
    app_gradle.write_text(text, encoding="utf-8")
    if result["sharedBaseLibraries"]:
        # AGP rejects duplicate classes in independent optional features. This
        # shared third-party infrastructure contains no feature business.
        # Full Guava replaces the Core graph's standalone ListenableFuture so
        # Media cannot package a second definition into its own Split.
        dependencies = {"okhttp": "com.squareup.okhttp3:okhttp:4.12.0",
                        "guava": "com.google.guava:guava:33.3.1-android"}
        with app_gradle.open("a", encoding="utf-8") as stream:
            stream.write('\ndependencies {\n' + ''.join(
                '    implementation("' + dependencies[name] + '")\n'
                for name in result["sharedBaseLibraries"]) + '}\n')
    manifest = android / "app/src/main/AndroidManifest.xml"
    tree = ET.parse(manifest)
    if any(m in modules for m in ("media", "browser")):
        # Dynamic features cannot override application-wide network policy.
        tree.getroot().find("application").set(A + "usesCleartextTraffic", "true")
    tree.write(manifest, encoding="unicode", xml_declaration=True)
    _, owners = load(root)
    flutter_root = Path(shutil.which("flutter")).resolve().parent.parent
    engine = (flutter_root / "bin/cache/engine.stamp").read_text(encoding="utf-8").strip()
    for module in modules:
        unit = android / module
        unit.mkdir()
        gradle = library_gradle(module, engine).replace('id("com.android.library")',
            'id("com.android.dynamic-feature")').replace("library_" + module, "feature_" + module)
        gradle = gradle.replace('    implementation(project(":core"))',
            '    implementation(project(":app"))\n    implementation(project(":core"))')
        (unit / "build.gradle.kts").write_text(gradle, encoding="utf-8")
        feature_manifest = ET.parse(root / "modules/android_manifests" / (module + ".xml"))
        element = feature_manifest.getroot()
        element.find("application").attrib.pop(A + "usesCleartextTraffic", None)
        dist = ET.Element(D + "module", {D + "instant": "false",
            D + "title": "@string/omniflow_" + module + "_split_name"})
        ET.SubElement(ET.SubElement(dist, D + "delivery"), D + "on-demand")
        ET.SubElement(dist, D + "fusing", {D + "include": "false"})
        element.insert(0, dist)
        target = unit / "src/main/AndroidManifest.xml"
        target.parent.mkdir(parents=True)
        feature_manifest.write(target, encoding="unicode", xml_declaration=True)
        # bundletool resolves on-demand module titles before that module is
        # installed; these small names must belong to the base resource table.
        strings = android / "app/src/main/res/values" / (module + "_split_name.xml")
        strings.parent.mkdir(parents=True, exist_ok=True)
        strings.write_text('<resources><string name="omniflow_' + module + '_split_name">OmniFlow ' +
                           module.title() + '</string></resources>\n', encoding="utf-8")
        for rel, owner in owners.items():
            if owner == module and rel.endswith(".kt"):
                target = unit / "src/main/kotlin/dev/omniflow/omniflow" / rel.removeprefix("native/android/")
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(root / rel, target)
    (output / "DYNAMIC_SPLIT_STAGE.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=Path)
    parser.add_argument("--modules", nargs="+", default=list(NATIVE_MODULES))
    parser.add_argument("--preflight", action="store_true")
    args = parser.parse_args()
    try:
        if args.preflight:
            result = plan(args.root.resolve(), args.modules)
        else:
            if args.output is None:
                raise CoreStageRejected("--output is required")
            result = generate(args.root.resolve(), args.output.absolute(), args.modules)
        print(json.dumps(result, indent=2))
        return 0
    except (CoreStageRejected, OSError, ValueError) as exc:
        print("DYNAMIC_SPLIT_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
