#!/usr/bin/env python3
"""Verify real signed Core/native Split APKs and their isolated staged sources.

This does not install or execute APKs. Android device acceptance remains a
separate check, even when every artifact verification here succeeds.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zipfile

from browser_split_release import PACKAGE, Refused, apk_identity, metadata, run_tool
from module_boundary_guard import BoundaryError, load
from verify_module_artifact import (
    ArtifactRejected, dex_class_definitions, fingerprint, matches, native_symbols,
)

NATIVE_MODULES = {"media", "browser", "home"}
PROFILE = {"schemaVersion": 1, "profile": "core", "installedModules": []}


def check_sources(root: Path, project: Path, owners: dict[str, str],
                  modules: list[str], errors: list[str]) -> dict:
    expected: set[str] = set()
    hashes = []
    for relative, owner in sorted(owners.items()):
        if relative.startswith("lib/"):
            if owner != "core":
                continue
            target = project / relative
        elif owner in {"core", *modules} and relative.endswith(".kt"):
            target = (project / "android" / owner /
                      "src/main/kotlin/dev/omniflow/omniflow" /
                      relative.removeprefix("native/android/"))
        else:
            continue
        staged = target.relative_to(project).as_posix()
        expected.add(staged)
        original = fingerprint(root / relative)
        copied = fingerprint(target) if target.is_file() and not target.is_symlink() else None
        hashes.append({"source": relative, "owner": owner, "staged": staged,
                       "sha256": original["sha256"],
                       "stagedSha256": None if copied is None else copied["sha256"]})
        if copied is None or original["sha256"] != copied["sha256"]:
            errors.append("Missing or changed staged source: " + relative)
    entry = project / "lib/main_module.dart"
    template = root / "modules/flutter_entries/core.dart"
    if not entry.is_file() or entry.is_symlink() or entry.read_bytes() != template.read_bytes():
        errors.append("Generated Flutter wrapper differs from Core template")
    expected.add("lib/main_module.dart")
    actual = {path.relative_to(project).as_posix()
              for path in (project / "lib").rglob("*.dart")}
    for unit in (project / "android").iterdir():
        if not unit.is_dir():
            continue
        source = unit / "src/main"
        for pattern in ("*.kt", "*.java"):
            actual.update(path.relative_to(project).as_posix()
                          for path in source.rglob(pattern)
                          if path.relative_to(source).as_posix() !=
                          "java/io/flutter/plugins/GeneratedPluginRegistrant.java")
    extras = sorted(actual - expected)
    if extras:
        errors.append("Unexpected or optional Dart/native staged sources: " + repr(extras))
    profile_path = project / "android/app/src/main/assets/omniflow/module_profile.json"
    if json.loads(profile_path.read_text(encoding="utf-8")) != PROFILE:
        errors.append("Staged base is not an empty Core profile")
    digest = hashlib.sha256(json.dumps(hashes, sort_keys=True,
                                      separators=(",", ":")).encode()).hexdigest()
    return {"sourceCount": len(hashes), "sourceTreeSha256": digest,
            "sourceHashes": hashes, "unexpectedSources": extras,
            "optionalDartIncluded": bool([p for p in extras if p.startswith("lib/")])}


def inspect_apk(path: Path, owner: str, aapt: str, apksigner: str,
                symbols: dict, errors: list[str],
                shared_base_libraries: set[str] | None = None) -> tuple[dict, set[str]]:
    initial = metadata(path)
    identity = apk_identity(path, aapt, apksigner)
    badging = run_tool([aapt, "dump", "badging", str(path)])
    package_line = next((line for line in badging.splitlines()
                         if line.startswith("package: ")), "")
    fields = dict(re.findall(r"([a-zA-Z]+)='([^']*)'", package_line))
    version_name = fields.get("versionName")
    if not version_name:
        errors.append(owner + " APK has no versionName")
    expected_split = "" if owner == "core" else owner
    if identity["packageName"] != PACKAGE or identity["splitName"] != expected_split:
        errors.append(owner + " APK package/split identity mismatch")
    if identity["versionCode"] <= 0:
        errors.append(owner + " APK versionCode is not positive")
    definitions: set[str] = set()
    dex_files = []
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            errors.append(owner + " APK has duplicate ZIP entries")
        dex_names = sorted(name for name in names
                           if re.fullmatch(r"classes(?:[1-9][0-9]*)?\.dex", name))
        if "classes.dex" not in dex_names:
            errors.append(owner + " APK has no primary DEX")
        for name in dex_names:
            data = archive.read(name)
            current = dex_class_definitions(data)
            if definitions & current:
                errors.append(owner + " APK repeats classes across DEX files")
            definitions |= current
            dex_files.append({"entry": name, "bytes": len(data),
                              "sha256": hashlib.sha256(data).hexdigest(),
                              "classCount": len(current)})
        if owner == "core":
            profile = json.loads(archive.read("assets/omniflow/module_profile.json"))
            if profile != PROFILE:
                errors.append("Signed base profile is not Core with installedModules=[]")
        elif any(name.startswith("assets/flutter_assets/") for name in names):
            errors.append(owner + " native Split unexpectedly contains Flutter payload")
    leaks, missing = [], []
    for source, item in symbols.items():
        if item["owner"] != owner:
            foreign = sorted(name for name in definitions if matches(name, item["allowed"]))
            if foreign:
                leaks.append({"source": source, "owner": item["owner"], "classes": foreign})
        else:
            missing.extend(base + ";" for base in item["declared"]
                           if base + ";" not in definitions)
    shared = shared_base_libraries or set()
    forbidden = (("Landroidx/media3/", "Landroidx/room/") +
                 (() if "okhttp" in shared else ("Lokhttp3/",))) if owner == "core" else ()
    libraries = sorted(name for name in definitions if name.startswith(forbidden))
    if leaks:
        errors.append(owner + " APK implements another source owner's classes")
    if missing:
        errors.append(owner + " APK omits expected native class definitions")
    if libraries:
        errors.append("Core APK contains forbidden optional library implementations")
    if metadata(path) != initial:
        errors.append(owner + " APK changed during verification")
    return ({"owner": owner, "path": str(path), "bytes": initial[1], "sha256": initial[0],
             **identity, "versionName": version_name, "dexClassCount": len(definitions),
             "dexFiles": dex_files, "foreignOwnerClasses": leaks,
             "missingDeclaredClasses": sorted(missing), "forbiddenLibraryClasses": libraries},
            definitions)


def verify(root: Path, project: Path, artifacts: Path, *, aapt: str,
           apksigner: str) -> dict:
    errors: list[str] = []
    result = {"schemaVersion": 1, "sourceRoot": str(root), "project": str(project),
              "artifactsDirectory": str(artifacts), "verified": False,
              "signatureVerified": False, "deviceTested": False, "errors": errors}
    try:
        stage_file = project / "DYNAMIC_SPLIT_STAGE.json"
        stage = json.loads(stage_file.read_text(encoding="utf-8"))
        modules = stage.get("nativeSplits")
        if (not isinstance(modules, list) or not modules or
                any(not isinstance(module, str) or module not in NATIVE_MODULES for module in modules) or
                len(set(modules)) != len(modules)):
            raise ArtifactRejected("Invalid native Split staging membership")
        shared = stage.get("sharedBaseLibraries", [])
        if (not isinstance(shared, list) or
                any(value not in {"okhttp", "guava"} for value in shared) or
                len(set(shared)) != len(shared)):
            raise ArtifactRejected("Unknown shared base library declaration")
        required = {"schemaVersion": 1, "baseProfile": "core", "installedModules": [],
                    "flutterTarget": "lib/main_core.dart", "configurationSplits": False,
                    "deferredDartIncluded": False}
        for key, value in required.items():
            if stage.get(key) != value:
                errors.append("Dynamic staging contract mismatch: " + key)
        _, owners = load(root)
        result["stageStatus"] = stage
        result["stageStatusFile"] = fingerprint(stage_file)
        result["sourceOwnershipManifest"] = fingerprint(root / "modules/source_owners.json")
        result["sources"] = check_sources(root, project, owners, modules, errors)
        symbols = native_symbols(root, owners)
        apks, class_owners, duplicates = [], {}, []
        for owner in ["core", *modules]:
            path = artifacts / ("OmniFlow-" + owner.title() + ".apk")
            evidence, definitions = inspect_apk(path, owner, aapt, apksigner, symbols, errors,
                                                set(shared))
            apks.append(evidence)
            for name in sorted(definitions):
                if name in class_owners:
                    duplicates.append({"class": name, "owners": [class_owners[name], owner]})
                else:
                    class_owners[name] = owner
        result["apks"] = apks
        result["duplicateClassesAcrossApks"] = duplicates
        if duplicates:
            errors.append("Base and/or native Split APKs contain duplicate class definitions")
        base = apks[0]
        for feature in apks[1:]:
            for key in ("packageName", "versionCode", "versionName", "signerSha256"):
                if feature[key] != base[key]:
                    errors.append(feature["owner"] + " differs from Core: " + key)
        result["configurationSplitsRequired"] = False
        result["signatureVerified"] = all(bool(apk["signerSha256"]) for apk in apks)
    except (ArtifactRejected, BoundaryError, Refused, OSError, ValueError, TypeError,
            KeyError, struct.error, zipfile.BadZipFile) as exc:
        errors.append(str(exc))
    result["verified"] = not errors
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--aapt", required=True)
    parser.add_argument("--apksigner", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    result = verify(args.root.resolve(), args.project.resolve(), args.artifacts.resolve(),
                    aapt=args.aapt, apksigner=args.apksigner)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"verified": result["verified"], "errors": result["errors"],
                      "output": str(args.output)}, ensure_ascii=False))
    return 0 if result["verified"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
