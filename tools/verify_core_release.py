#!/usr/bin/env python3
"""Measure and verify a staged ARM64 Core Release APK, without running Android.

Reports actual archive sizes, AOT/ABI, version/signature and defined DEX classes.
R8 mapping is used to recover original names before checking feature isolation.
No private key or signing password is read by this verifier.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

from module_boundary_guard import load
from stage_core_profile import zip_abi_plan, ZIP_HOST_KEEP_RULES
from verify_module_artifact import ArtifactRejected, dex_class_definitions, native_symbols, matches
from verify_zip_binary_compatibility import verify_core_host_extensibility
from verify_zip_release_pair import (ReleasePairRejected, checked_command,
                                     inspect_core_apk, parse_badging, parse_apk_signer)


class CoreReleaseRejected(ValueError):
    pass


def verify_version(actual_code: int, status: dict, pubspec: str) -> None:
    expected = re.search(r"(?m)^version:\s*([0-9]+\.[0-9]+\.[0-9]+)\+([1-9][0-9]*)\s*$", pubspec)
    if expected is None:
        raise CoreReleaseRejected("Source pubspec has no explicit Android version")
    name, code = expected.group(1), int(expected.group(2))
    if (status.get("androidVersionName"), status.get("androidVersionCode")) != (name, code):
        raise CoreReleaseRejected("Staged version differs from current source pubspec")
    if actual_code != code:
        raise CoreReleaseRejected("Actual APK versionCode differs from source pubspec")


def recover_names(definitions: set[str], mapping: str) -> set[str]:
    """One minified class can represent several original classes after merging."""
    restored = set(definitions)
    for original, renamed in re.findall(r"(?m)^([^ #\s]+) -> ([^\s]+):$", mapping):
        actual = "L" + renamed.replace(".", "/") + ";"
        if actual in definitions:
            restored.add("L" + original.replace(".", "/") + ";")
    return restored


def inspect_archive(apk: Path, *, mapping: str, forbidden: set[str],
                    expected_abi: set[str] | None = None) -> dict:
    abi = inspect_core_apk(apk)
    totals: dict[str, dict] = {}
    definitions: set[str] = set()
    with zipfile.ZipFile(apk) as archive:
        entries = archive.infolist()
        if len(entries) != len({entry.filename for entry in entries}):
            raise CoreReleaseRejected("Duplicate APK entry")
        profile = json.loads(archive.read("assets/omniflow/module_profile.json"))
        if profile != {"schemaVersion": 1, "profile": "core", "installedModules": []}:
            raise CoreReleaseRejected("APK does not declare an empty Core profile")
        if any("kernel_blob.bin" in entry.filename for entry in entries):
            raise CoreReleaseRejected("Debug Flutter kernel found in Release APK")
        dex_names = []
        for entry in entries:
            name = entry.filename
            is_dex = bool(re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name))
            category = "dex" if is_dex else "native" if name.startswith("lib/") else "flutterAssets" if name.startswith("assets/flutter_assets/") else "other"
            group = totals.setdefault(category, {"compressedBytes": 0, "uncompressedBytes": 0})
            group["compressedBytes"] += entry.compress_size
            group["uncompressedBytes"] += entry.file_size
            if is_dex:
                classes = dex_class_definitions(archive.read(name))
                if definitions & classes:
                    raise CoreReleaseRejected("Duplicate class definition across Core DEX files")
                definitions.update(classes)
                dex_names.append(name)
        original_names = recover_names(definitions, mapping)
        # Okio can also arrive through Core's shared_preferences/DataStore
        # plugin. Browser's loader isolates its own HTTP stack; an Okio class
        # alone is not evidence that Browser implementation leaked into Core.
        leaked = sorted(name for name in original_names if matches(name, forbidden) or
                        name.startswith(("Landroidx/media3/", "Landroidx/room/", "Lokhttp3/")))
        if leaked:
            raise CoreReleaseRejected("Optional implementation in Core DEX: " + ", ".join(leaked[:8]))
        required = {"Ldev/omniflow/omniflow/" + name + ";" for name in
                    ("RouterEntryActivity", "MainActivity", "BrowserHostActivity",
                     "HostedBrowserScreen", "ZipBrowserEntrypoint", "ZipProbeEntrypoint",
                     "ModuleHostActivity", "ModuleHostService", "ZipModuleProviderEntrypointV1")}
        if not required.issubset(original_names):
            raise CoreReleaseRejected("Required Core host classes missing: " + ", ".join(sorted(required - original_names)))
        # Public ZIP ABI must retain literal names, not merely appear in mapping.
        if not (required - {"Ldev/omniflow/omniflow/RouterEntryActivity;", "Ldev/omniflow/omniflow/MainActivity;"}).issubset(definitions):
            raise CoreReleaseRejected("ZIP host binary names were obfuscated")
        if expected_abi and not expected_abi.issubset(definitions):
            raise CoreReleaseRejected("Source-linked ZIP ABI missing or renamed: " +
                                      ", ".join(sorted(expected_abi - definitions)[:8]))
        largest = sorted(entries, key=lambda item: item.compress_size, reverse=True)[:15]
        dependency_counts = {prefix: sum(name.startswith("L" + prefix.replace(".", "/") + "/")
                                        for name in original_names)
                             for prefix in ("kotlin", "kotlinx.coroutines", "androidx.datastore", "okio", "okhttp3", "androidx.media3", "androidx.room")}
        return {**abi, "dexFiles": sorted(dex_names), "dexDefinedClasses": len(definitions),
                "dependencyClassCounts": dependency_counts,
                "zipAbiTypesChecked": len(expected_abi or set()),
                "sizeBreakdown": totals, "optionalImplementationClasses": [],
                "largestEntries": [{"name": item.filename, "compressedBytes": item.compress_size,
                                    "uncompressedBytes": item.file_size} for item in largest]}


def verify(root: Path, project: Path, apk: Path, *, aapt: Path, apksigner: Path) -> dict:
    _, owners = load(root)
    symbols = native_symbols(root, owners)
    forbidden = set().union(*(item["allowed"] for item in symbols.values() if item["owner"] != "core"))
    status = json.loads((project / "CORE_STAGE_STATUS.json").read_text(encoding="utf-8"))
    abi = zip_abi_plan(root, owners)
    if json.loads((project / "CORE_ZIP_ABI.json").read_text(encoding="utf-8")) != abi:
        raise CoreReleaseRejected("Staged ZIP ABI inventory differs from source references")
    source_rules = (root / ZIP_HOST_KEEP_RULES).read_bytes()
    if (project / "android/app/omniflow_zip_host_v1.pro").read_bytes() != source_rules:
        raise CoreReleaseRejected("Staged ZIP host keep rules differ from source")
    expected_types = {item["class"] for item in abi}
    expected_types.update(re.findall(r" class (dev\.omniflow\.[A-Za-z0-9_.]+) \{",
                                    source_rules.decode("utf-8")))
    expected_abi = {"L" + name.replace(".", "/") + ";" for name in expected_types}
    for relative, owner in owners.items():
        if owner != "core":
            continue
        staged = project / relative if relative.startswith("lib/") else project / "android/app/src/main/kotlin/dev/omniflow/omniflow" / relative.removeprefix("native/android/")
        if not staged.is_file() or staged.read_bytes() != (root / relative).read_bytes():
            raise CoreReleaseRejected("Core staging source differs: " + relative)
    mapping_path = project / "build/app/outputs/mapping/release/mapping.txt"
    if not mapping_path.is_file():
        raise CoreReleaseRejected("Release R8 mapping missing; shrinker execution unconfirmed")
    mapping = mapping_path.read_text(encoding="utf-8")
    archive = inspect_archive(apk, mapping=mapping, forbidden=forbidden, expected_abi=expected_abi)
    extension_abi = verify_core_host_extensibility(apk)
    version = parse_badging(checked_command(str(aapt), "dump", "badging", str(apk)))
    verify_version(version, status, (root / "pubspec.yaml").read_text(encoding="utf-8"))
    media_resources = None
    if version >= 15:
        from media_resource_bridge import load_inputs, parse_resource_dump, bind_symbols
        if not status.get("mediaResourceBridge"):
            raise CoreReleaseRejected("Core 15 requires the pinned Media resource bridge")
        bridge = project / "android/app/media-resource-bridge/resource-inputs.json"
        resource_inputs, symbols = load_inputs(bridge)
        resource_table = parse_resource_dump(checked_command(str(aapt.with_name("aapt2.exe" if sys.platform == "win32" else "aapt2")),
                                                            "dump", "resources", str(apk)))
        bindings = [bind_symbols(package, parsed, resource_table) for package, parsed in symbols]
        media_resources = {"media3Version": resource_inputs["media3Version"],
                           "resourceFieldsChecked": sum(len(b["scalars"]) for b in bindings),
                           "styleableArraysChecked": sum(len(b["arrays"]) for b in bindings),
                           "implementationClasses": 0}
    certificate = parse_apk_signer(checked_command(str(apksigner), "verify", "--print-certs", str(apk)))
    purpose = status.get("releaseSigningPurpose")
    if purpose not in {"local-test", "production"}:
        raise CoreReleaseRejected("Unknown release signing purpose")
    return {"schemaVersion": 1, "verified": True, "apk": str(apk),
            "apkBytes": apk.stat().st_size, "apkSha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
            "versionCode": version, "certificateSha256": certificate,
            "buildMode": "release", "signingPurpose": purpose,
            "productionRelease": purpose == "production", "r8Mapping": str(mapping_path),
            "stagedSourcesMatch": True, "mediaResourceBridge": media_resources,
            "deviceTested": False, **archive, **extension_abi}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("root", "project", "apk", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        result = verify(args.root.resolve(), args.project, args.apk,
                        aapt=args.aapt, apksigner=args.apksigner)
        args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print("CORE_RELEASE_VERIFIED: " + str(result["apkBytes"]) + " bytes; " + result["signingPurpose"] + "; device test NOT RUN")
        return 0
    except (CoreReleaseRejected, ReleasePairRejected, ArtifactRejected, OSError, ValueError, KeyError) as exc:
        print("CORE_RELEASE_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
