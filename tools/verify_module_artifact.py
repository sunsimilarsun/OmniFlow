#!/usr/bin/env python3
"""Verify actual Core + one-module staging, AARs and APK class definitions.

This is an isolation verifier, not a compiler, signature verifier or device test.
DEX type/string references do not count as implemented classes: only class_defs
are inspected, so Core's allowlisted reflection names cannot create false leaks.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import sys
import zipfile

from module_boundary_guard import BoundaryError, KOTLIN_NONCODE, load
from module_build_profile import ProfileRejected, load_profile


class ArtifactRejected(ValueError):
    pass


def fingerprint(path: Path) -> dict:
    data = path.read_bytes()
    return {"path": str(path), "bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest()}


def dex_class_definitions(data: bytes) -> set[str]:
    """Read standard little-endian DEX class_defs, with bounded table access."""
    if len(data) < 112 or not re.fullmatch(rb"dex\n0[0-9]{2}\x00", data[:8]):
        raise ArtifactRejected("Invalid DEX magic or truncated header")

    def u32(offset: int) -> int:
        if offset < 0 or offset + 4 > len(data):
            raise ArtifactRejected("DEX integer lies outside file")
        return struct.unpack_from("<I", data, offset)[0]

    if u32(32) != len(data) or u32(36) < 112 or u32(40) != 0x12345678:
        raise ArtifactRejected("Unsupported DEX size/header/endianness")

    def table(count_offset: int, stride: int) -> tuple[int, int]:
        count, offset = u32(count_offset), u32(count_offset + 4)
        if offset > len(data) or count > (len(data) - offset) // stride:
            raise ArtifactRejected("DEX table lies outside file")
        return count, offset

    string_count, string_offset = table(56, 4)
    type_count, type_offset = table(64, 4)
    class_count, class_offset = table(96, 32)

    def descriptor(type_index: int) -> str:
        if type_index >= type_count:
            raise ArtifactRejected("DEX class has invalid type index")
        string_index = u32(type_offset + type_index * 4)
        if string_index >= string_count:
            raise ArtifactRejected("DEX type has invalid descriptor index")
        position = u32(string_offset + string_index * 4)
        # string_data_item begins with a ULEB128 UTF-16 length. Descriptor
        # decoding does not search unrelated string literals for class names.
        for _ in range(5):
            if position >= len(data):
                raise ArtifactRejected("Truncated DEX string length")
            value = data[position]
            position += 1
            if value < 128:
                break
        else:
            raise ArtifactRejected("Invalid DEX ULEB128 string length")
        end = data.find(b"\x00", position)
        if end < 0:
            raise ArtifactRejected("Unterminated DEX descriptor")
        try:
            text = data[position:end].decode("utf-8", errors="surrogatepass")
        except UnicodeError as exc:
            raise ArtifactRejected("Invalid DEX class descriptor encoding") from exc
        if not (text.startswith("L") and text.endswith(";") and len(text) > 2):
            raise ArtifactRejected("DEX class_def is not a class descriptor")
        return text

    definitions = [descriptor(u32(class_offset + index * 32))
                   for index in range(class_count)]
    if len(set(definitions)) != class_count:
        raise ArtifactRejected("Duplicate class_defs inside DEX")
    return set(definitions)


def jvm_class_definition(data: bytes) -> str:
    """Read this_class from a class file, ignoring referenced constant classes."""
    if len(data) < 10 or data[:4] != b"\xca\xfe\xba\xbe":
        raise ArtifactRejected("Invalid JVM class header")
    position = 8

    def take(size: int) -> bytes:
        nonlocal position
        if size > len(data) - position:
            raise ArtifactRejected("Truncated JVM class constant pool")
        result = data[position:position + size]
        position += size
        return result

    def u16() -> int:
        return struct.unpack(">H", take(2))[0]

    count = u16()
    pool: dict[int, object] = {}
    index = 1
    while index < count:
        tag = take(1)[0]
        if tag == 1:
            # Metadata/string literals use modified UTF-8 (including overlong
            # NUL). Their bytes are irrelevant to this_class; do not decode
            # every constant as ordinary UTF-8 and reject valid Kotlin metadata.
            pool[index] = take(u16())
        elif tag == 7:
            pool[index] = ("class", u16())
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            take(4)
        elif tag in (5, 6):
            take(8)
            index += 1  # Long/double constants reserve two pool slots.
        elif tag in (8, 16, 19, 20):
            take(2)
        elif tag == 15:
            take(3)
        else:
            raise ArtifactRejected("Unknown JVM constant pool tag")
        index += 1
    take(2)  # access_flags
    definition = pool.get(u16())
    if not isinstance(definition, tuple) or definition[0] != "class":
        raise ArtifactRejected("Invalid JVM this_class")
    encoded_name = pool.get(definition[1])
    if not isinstance(encoded_name, bytes):
        raise ArtifactRejected("Invalid JVM class name constant")
    name = encoded_name.decode("utf-8", errors="surrogatepass")
    if not name or name.startswith("["):
        raise ArtifactRejected("Invalid JVM class name")
    return "L" + name + ";"


DECLARATION = re.compile(
    r"(?m)^(?:(?:internal|public|private|protected|data|sealed|enum|"
    r"annotation|value|open|abstract|final|expect|actual|inline|fun)\s+)*"
    r"(?:class|object|interface)\s+([A-Z][A-Za-z0-9_]*)\b"
)


def native_symbols(root: Path, owners: dict[str, str]) -> dict[str, dict]:
    """Known source-owned top-level classes plus Kotlin file facades."""
    inventory = {}
    for relative, owner in owners.items():
        if not relative.endswith(".kt"):
            continue
        raw = (root / relative).read_text(encoding="utf-8-sig")
        package = re.search(r"(?m)^\s*package\s+([A-Za-z0-9_.]+)", raw)
        if package is None:
            raise ArtifactRejected("Kotlin source has no package: " + relative)
        code = KOTLIN_NONCODE.sub(lambda match: " " * len(match.group(0)), raw)
        prefix = "L" + package.group(1).replace(".", "/") + "/"
        declared = {prefix + name for name in DECLARATION.findall(code)}
        jvm_name = re.search(r'@file:JvmName\("([A-Za-z0-9_]+)"\)', raw)
        facade = jvm_name.group(1) if jvm_name else Path(relative).stem + "Kt"
        inventory[relative] = {"owner": owner, "declared": declared,
                               "allowed": declared | {prefix + facade}}
    return inventory


def matches(descriptor: str, bases: set[str]) -> bool:
    return any(descriptor == base + ";" or descriptor.startswith(base + "$")
               for base in bases)


def check_sources(root: Path, project: Path, module: str,
                  owners: dict[str, str], errors: list[str]) -> dict:
    selected = {"core", module}
    expected = sorted(path for path, owner in owners.items() if owner in selected)
    status_path = project / "MODULE_STAGE_STATUS.json"
    status = json.loads(status_path.read_text(encoding="utf-8"))
    units = ["core"] + ([] if module == "core" else ["feature"])
    expected_status = {
        "module": module, "sourcePaths": expected,
        "sourceCounts": {owner: sum(value == owner for value in owners.values())
                         for owner in sorted(selected)},
        "installedModules": [] if module == "core" else [module],
        "nativeCompilationUnits": units, "dynamicSplit": False,
    }
    for key, value in expected_status.items():
        if status.get(key) != value:
            errors.append("MODULE_STAGE_STATUS mismatch: " + key)
    # An independent build must not become stale when an unrelated owner adds
    # or retires a source. Selected paths/hashes and compiled definitions remain
    # strict; this inventory-only count is retained as historical evidence.
    recorded_excluded = status.get("excludedSources")
    if type(recorded_excluded) is not int or recorded_excluded < 0:
        errors.append("Invalid historical excluded source count")

    hashes, expected_targets = [], set()
    for relative in expected:
        owner = owners[relative]
        if relative.startswith("lib/"):
            target = project / relative
        elif relative.startswith("native/android/") and relative.endswith(".kt"):
            unit = "core" if owner == "core" else "feature"
            target = (project / "android" / unit / "src/main/kotlin/dev/omniflow/omniflow"
                      / relative.removeprefix("native/android/"))
        else:
            raise ArtifactRejected("Unexpected staged source: " + relative)
        expected_targets.add(target.relative_to(project).as_posix())
        source_hash = fingerprint(root / relative)
        staged_hash = fingerprint(target) if target.is_file() and not target.is_symlink() else None
        hashes.append({"source": relative, "owner": owner,
                       "bytes": source_hash["bytes"], "sha256": source_hash["sha256"],
                       "staged": target.relative_to(project).as_posix(),
                       "stagedBytes": None if staged_hash is None else staged_hash["bytes"],
                       "stagedSha256": None if staged_hash is None else staged_hash["sha256"]})
        if staged_hash is None or source_hash["sha256"] != staged_hash["sha256"]:
            errors.append("Missing or changed staged source: " + relative)

    entry = project / "lib/main_module.dart"
    template = root / "modules/flutter_entries" / (module + ".dart")
    if not entry.is_file() or entry.read_bytes() != template.read_bytes():
        errors.append("Generated Flutter entry differs from selected module template")
    expected_targets.add("lib/main_module.dart")
    actual = {path.relative_to(project).as_posix()
              for path in (project / "lib").rglob("*.dart")}
    for unit in ("app", "core", "feature"):
        directory = project / "android" / unit / "src/main"
        actual.update(path.relative_to(project).as_posix()
                      for extension in ("*.kt", "*.java")
                      for path in directory.rglob(extension)
                      if path.relative_to(directory).as_posix() !=
                      "java/io/flutter/plugins/GeneratedPluginRegistrant.java")
    extras = sorted(actual - expected_targets)
    if extras:
        errors.append("Unexpected or unselected staged sources: " + repr(extras))
    digest = hashlib.sha256(json.dumps(hashes, sort_keys=True,
                           separators=(",", ":")).encode()).hexdigest()
    return {"stageStatus": status, "stageStatusFile": fingerprint(status_path),
            "sourceCount": len(expected), "sourceTreeSha256": digest,
            "sourceHashes": hashes, "unexpectedSources": extras,
            "excludedSourcesAtStaging": recorded_excluded,
            "excludedSourcesInCurrentInventory": len(owners) - len(expected),
            "flutterEntry": fingerprint(entry) if entry.is_file() else None}


def inspect_aar(project: Path, module: str, unit: str, symbols: dict,
                errors: list[str]) -> dict:
    owner = "core" if unit == "core" else module
    candidates = [project / "build" / unit / "outputs/aar" / (unit + "-debug.aar"),
                  project / "android" / unit / "build/outputs/aar" / (unit + "-debug.aar")]
    existing = [path for path in candidates if path.is_file()]
    if len(existing) != 1:
        raise ArtifactRejected("Expected exactly one built " + unit + " debug AAR")
    artifact = existing[0]
    owned = {path: item for path, item in symbols.items() if item["owner"] == owner}
    allowed = set().union(*(item["allowed"] for item in owned.values())) if owned else set()
    namespace = "Ldev/omniflow/omniflow/library_" + owner + "/"
    generated = {namespace + "R", namespace + "BuildConfig"}
    definitions: set[str] = set()
    with zipfile.ZipFile(artifact) as aar:
        if "classes.jar" not in aar.namelist():
            if owned:
                errors.append(unit + " AAR is missing classes.jar")
            jar_data = None
        else:
            jar_data = aar.read("classes.jar")
            with zipfile.ZipFile(io.BytesIO(jar_data)) as jar:
                for name in jar.namelist():
                    if not name.endswith(".class"):
                        continue
                    descriptor = jvm_class_definition(jar.read(name))
                    if descriptor != "L" + name[:-6] + ";":
                        raise ArtifactRejected("JAR entry differs from its JVM this_class: " + name)
                    definitions.add(descriptor)
        # A library dependency should remain an external Gradle dependency;
        # embedding arbitrary jars would evade the classes.jar owner audit.
        embedded_jars = [name for name in aar.namelist()
                         if name.endswith(".jar") and name != "classes.jar"]
        if embedded_jars:
            errors.append(unit + " AAR has unaudited embedded jars: " + repr(embedded_jars))
    foreign = sorted(name for name in definitions
                     if not matches(name, allowed | generated))
    if foreign:
        errors.append(unit + " AAR contains classes outside its source owner")
    missing = sorted(base + ";" for item in owned.values() for base in item["declared"]
                     if base + ";" not in definitions)
    if missing:
        errors.append(unit + " AAR is missing declared source classes")
    return {"unit": unit, "owner": owner, **fingerprint(artifact),
            "nativeSourceCount": len(owned), "emptyNativeModule": not owned,
            "classesJarPresent": jar_data is not None,
            "classesJarBytes": None if jar_data is None else len(jar_data),
            "classesJarSha256": None if jar_data is None else hashlib.sha256(jar_data).hexdigest(),
            "classCount": len(definitions), "foreignClasses": foreign,
            "missingDeclaredClasses": missing, "embeddedJars": embedded_jars}


def inspect_apk(project: Path, module: str, profile: dict, symbols: dict,
                errors: list[str]) -> dict:
    candidates = [project / "build/app/outputs/flutter-apk/app-debug.apk",
                  project / "build/app/outputs/apk/debug/app-debug.apk"]
    apk = next((path for path in candidates if path.is_file()), None)
    if apk is None:
        raise ArtifactRejected("No built debug APK in isolated project")
    with zipfile.ZipFile(apk) as archive:
        actual_profile = json.loads(archive.read("assets/omniflow/module_profile.json"))
        if actual_profile != profile:
            errors.append("APK module_profile.json differs from selected build profile")
        dex_names = sorted(name for name in archive.namelist()
                           if re.fullmatch(r"classes(?:[1-9][0-9]*)?\.dex", name))
        if "classes.dex" not in dex_names:
            raise ArtifactRejected("APK contains no primary DEX")
        definitions: set[str] = set()
        dex_files = []
        for name in dex_names:
            data = archive.read(name)
            current = dex_class_definitions(data)
            if definitions & current:
                errors.append("Duplicate classes across APK DEX files: " + name)
            definitions |= current
            dex_files.append({"entry": name, "bytes": len(data),
                              "sha256": hashlib.sha256(data).hexdigest(),
                              "classCount": len(current)})
    leaks = []
    missing_selected = []
    for source, item in symbols.items():
        if item["owner"] not in {"core", module}:
            leaked = sorted(name for name in definitions if matches(name, item["allowed"]))
            if leaked:
                leaks.append({"owner": item["owner"], "source": source, "classes": leaked})
        else:
            missing_selected.extend(base + ";" for base in item["declared"]
                                    if base + ";" not in definitions)
    forbidden = ["Landroidx/room/"]
    if module != "media":
        forbidden.append("Landroidx/media3/")
    if module not in {"media", "browser"}:
        forbidden.append("Lokhttp3/")
    libraries = sorted(name for name in definitions if name.startswith(tuple(forbidden)))
    if leaks:
        errors.append("APK implements classes belonging to unselected modules")
    if missing_selected:
        errors.append("APK omits selected source-owned class definitions")
    if libraries:
        errors.append("APK contains libraries forbidden for selected module")
    return {"apk": str(apk), "bytes": apk.stat().st_size,
            "sha256": fingerprint(apk)["sha256"], "moduleProfile": actual_profile,
            "dexClassCount": len(definitions), "dexFiles": dex_files,
            "unselectedNativeClassLeaks": leaks,
            "missingSelectedClasses": sorted(missing_selected),
            "forbiddenLibraryClasses": libraries}


def verify(root: Path, project: Path, module: str) -> dict:
    errors: list[str] = []
    result = {"schemaVersion": 1, "module": module,
              "sourceRoot": str(root), "project": str(project),
              "verified": False, "signatureVerified": False,
              "signatureVerification": "NOT_RUN: verify externally with apksigner",
              "deviceTested": False, "dynamicSplit": False, "errors": errors}
    try:
        _, owners = load(root)
        profile = load_profile(root, module)
        if profile["installedModules"] != ([] if module == "core" else [module]):
            raise ArtifactRejected("Selected profile is not Core plus exactly one module")
        result["sourceOwnershipManifest"] = fingerprint(root / "modules/source_owners.json")
        result["sources"] = check_sources(root, project, module, owners, errors)
        symbols = native_symbols(root, owners)
        result["aars"] = [inspect_aar(project, module, unit, symbols, errors)
                          for unit in ["core"] + ([] if module == "core" else ["feature"])]
        result.update(inspect_apk(project, module, profile, symbols, errors))
    except (ArtifactRejected, BoundaryError, ProfileRejected, OSError, ValueError,
            KeyError, struct.error, zipfile.BadZipFile) as exc:
        errors.append(str(exc))
    result["verified"] = not errors
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--module", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = verify(args.root.resolve(), args.project.resolve(), args.module)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                           encoding="utf-8")
    print(json.dumps({"module": args.module, "verified": result["verified"],
                      "errors": result["errors"], "output": str(args.output)},
                     ensure_ascii=False))
    return 0 if result["verified"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
