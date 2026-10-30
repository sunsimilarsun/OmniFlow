#!/usr/bin/env python3
"""Check literal DEX ABI, access flags and inheritance across a ZIP loader.

This is a conservative artifact gate, not ART execution or signature verification.
Shared Core/Kotlin/Flutter member IDs are resolved through declared inheritance;
Android/JDK resolution is reported as deferred. Protected receiver flow, dynamic
reflection, initialization and full bytecode verification still require Android.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass, field
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zipfile

PUBLIC, PRIVATE, PROTECTED, STATIC, FINAL, INTERFACE = 1, 2, 4, 8, 16, 512
SHARED = ("Ldev/omniflow/", "Lkotlin/", "Lio/flutter/", "Landroidx/", "Landroid/support/")
PLATFORM = ("Ljava/", "Ljavax/", "Landroid/", "Lorg/json/")


def is_platform(name: str) -> bool:
    # androidx.media ships legacy android.support Binder compatibility classes;
    # those belong to the module, never to the Android framework bootclasspath.
    return name.startswith(PLATFORM) and not name.startswith("Landroid/support/")
Member = tuple[str, str, str]


class BinaryCompatibilityRejected(ValueError):
    pass


@dataclass
class DexImage:
    classes: dict[str, tuple[int, tuple[str, ...]]] = field(default_factory=dict)
    methods: dict[Member, int] = field(default_factory=dict)
    fields: dict[Member, int] = field(default_factory=dict)
    method_refs: set[Member] = field(default_factory=set)
    field_refs: set[Member] = field(default_factory=set)
    # (caller class, method/field, member reference, opcode)
    uses: set[tuple[str, str, Member, int]] = field(default_factory=set)
    type_uses: set[tuple[str, str]] = field(default_factory=set)


def parse_dex(data: bytes) -> DexImage:
    def require(at: int, size: int) -> None:
        if at < 0 or size < 0 or at > len(data) - size:
            raise BinaryCompatibilityRejected("DEX data lies outside file")

    def u32(at: int) -> int:
        require(at, 4)
        return struct.unpack_from("<I", data, at)[0]

    def u16(at: int) -> int:
        require(at, 2)
        return struct.unpack_from("<H", data, at)[0]

    def uleb(at: int) -> tuple[int, int]:
        value = 0
        for i in range(5):
            require(at, 1)
            byte = data[at]
            at += 1
            if i == 4 and byte > 15:
                raise BinaryCompatibilityRejected("Invalid DEX ULEB128")
            value |= (byte & 127) << (i * 7)
            if byte < 128:
                return value, at
        raise BinaryCompatibilityRejected("Invalid DEX ULEB128")

    def table(at: int, stride: int) -> range:
        count, offset = u32(at), u32(at + 4)
        require(offset, count * stride)
        return range(offset, offset + count * stride, stride)

    def item(items: list, index: int):
        if index >= len(items):
            raise BinaryCompatibilityRejected("DEX index outside table")
        return items[index]

    if (len(data) < 112 or not re.fullmatch(rb"dex\n0[0-9]{2}\x00", data[:8]) or
            u32(32) != len(data) or u32(36) != 112 or u32(40) != 0x12345678):
        raise BinaryCompatibilityRejected("Unsupported DEX header")
    strings = []
    for at in table(56, 4):
        _, start = uleb(u32(at))
        end = data.find(b"\0", start)
        if end < 0:
            raise BinaryCompatibilityRejected("Unterminated DEX string")
        # All descriptors/member names used here are ASCII. Other string pool
        # entries may use MUTF-8 and are not used as linkage evidence.
        strings.append(data[start:end].decode("utf-8", errors="replace"))
    types = [item(strings, u32(at)) for at in table(64, 4)]

    def type_list(at: int) -> list[str]:
        if not at:
            return []
        count = u32(at)
        require(at + 4, count * 2)
        return [item(types, u16(at + 4 + i * 2)) for i in range(count)]

    protos = ["(" + "".join(type_list(u32(at + 8))) + ")" + item(types, u32(at + 4))
              for at in table(72, 12)]
    fields = [(item(types, u16(at)), item(strings, u32(at + 4)), item(types, u16(at + 2)))
              for at in table(80, 8)]
    methods = [(item(types, u16(at)), item(strings, u32(at + 4)), item(protos, u16(at + 2)))
               for at in table(88, 8)]
    result = DexImage(method_refs=set(methods), field_refs=set(fields))

    # Standard DEX instruction widths in 16-bit code units. Reserved/quickened
    # opcodes are rejected: an APK/ZIP must contain standard, unquickened DEX.
    widths = {}
    for width, opcodes in (
        (1, [0x00, 0x01, 0x04, 0x07, *range(0x0a, 0x13), 0x1d, 0x1e,
             0x21, 0x27, 0x28, *range(0x7b, 0x90), *range(0xb0, 0xd0)]),
        (2, [0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c,
             0x1f, 0x20, 0x22, 0x23, 0x29, *range(0x2d, 0x3e),
             *range(0x44, 0x6e), *range(0x90, 0xb0), *range(0xd0, 0xe3), 0xfe, 0xff]),
        (3, [0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, *range(0x24, 0x27),
             *range(0x2a, 0x2d), *range(0x6e, 0x73), *range(0x74, 0x79), 0xfc, 0xfd]),
        (4, [0xfa, 0xfb]), (5, [0x18]),
    ):
        widths.update({opcode: width for opcode in opcodes})

    def scan_code(caller: str, at: int) -> None:
        if not at:
            return
        count = u32(at + 12)
        start = at + 16
        require(start, count * 2)
        position = 0
        while position < count:
            unit = u16(start + position * 2)
            opcode = unit & 255
            width = widths.get(opcode)
            if width is None:
                raise BinaryCompatibilityRejected("Unsupported DEX opcode: " + hex(opcode))
            if opcode == 0 and unit:
                # Switch/array payloads are data, not instructions/member IDs.
                if position + 2 > count:
                    raise BinaryCompatibilityRejected("Truncated DEX payload")
                size = u16(start + (position + 1) * 2)
                if unit == 0x100:
                    width = 4 + size * 2
                elif unit == 0x200:
                    width = 2 + size * 4
                elif unit == 0x300:
                    width = 4 + (size * u32(start + (position + 2) * 2) + 1) // 2
                else:
                    raise BinaryCompatibilityRejected("Unknown DEX payload")
            if position + width > count:
                raise BinaryCompatibilityRejected("Truncated DEX instruction")
            if opcode in (*range(0x6e, 0x73), *range(0x74, 0x79), 0xfa, 0xfb):
                result.uses.add((caller, "method", item(methods, u16(start + (position + 1) * 2)), opcode))
            elif 0x52 <= opcode <= 0x6d:
                result.uses.add((caller, "field", item(fields, u16(start + (position + 1) * 2)), opcode))
            elif opcode in (0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25):
                result.type_uses.add((caller, item(types, u16(start + (position + 1) * 2))))
            position += width

    for at in table(96, 32):
        owner = item(types, u32(at))
        if owner in result.classes:
            raise BinaryCompatibilityRejected("Duplicate DEX class definition")
        parent = u32(at + 8)
        parents = ([] if parent == 0xffffffff else [item(types, parent)]) + type_list(u32(at + 12))
        result.classes[owner] = (u32(at + 4), tuple(parents))
        cursor = u32(at + 24)
        if not cursor:
            continue
        counts = []
        for _ in range(4):
            count, cursor = uleb(cursor)
            counts.append(count)
        for count in counts[:2]:
            index = 0
            for _ in range(count):
                diff, cursor = uleb(cursor)
                access, cursor = uleb(cursor)
                index += diff
                member = item(fields, index)
                if member[0] != owner or member in result.fields:
                    raise BinaryCompatibilityRejected("Invalid DEX field definition")
                result.fields[member] = access
        for count in counts[2:]:
            index = 0
            for _ in range(count):
                diff, cursor = uleb(cursor)
                access, cursor = uleb(cursor)
                code, cursor = uleb(cursor)
                index += diff
                member = item(methods, index)
                if member[0] != owner or member in result.methods:
                    raise BinaryCompatibilityRejected("Invalid DEX method definition")
                result.methods[member] = access
                scan_code(owner, code)
    return result


def read_archive(path: Path) -> DexImage:
    result = DexImage()
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise BinaryCompatibilityRejected("Duplicate archive entry")
        dex_names = [name for name in names if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name)]
        if not dex_names:
            raise BinaryCompatibilityRejected("Archive contains no DEX")
        for name in dex_names:
            part = parse_dex(archive.read(name))
            if result.classes.keys() & part.classes.keys():
                raise BinaryCompatibilityRejected("Duplicate class across DEX files")
            for field_name in ("classes", "methods", "fields", "method_refs", "field_refs", "uses", "type_uses"):
                getattr(result, field_name).update(getattr(part, field_name))
    return result


LIFECYCLE = {
    "onCreate": "(Landroid/os/Bundle;)V", "onResume": "()V", "onPause": "()V",
    "onDestroy": "()V", "onNewIntent": "(Landroid/content/Intent;)V",
    "onSaveInstanceState": "(Landroid/os/Bundle;)V",
    "onActivityResult": "(IILandroid/content/Intent;)V", "onBackPressed": "()V",
    "dispatchTouchEvent": "(Landroid/view/MotionEvent;)Z",
}


def core_host_issues(core: DexImage) -> list[dict]:
    issues = []
    for short in ("HostedBrowserScreen", "HostedModuleScreen"):
        owner = "Ldev/omniflow/omniflow/" + short + ";"
        access = core.classes.get(owner, (0, ()))[0]
        if not access & PUBLIC or access & (FINAL | INTERFACE):
            issues.append({"code": "HOST_CLASS_NOT_EXTENSIBLE", "class": owner, "accessFlags": access})
        for name, descriptor in LIFECYCLE.items():
            flags = core.methods.get((owner, name, descriptor), 0)
            if not flags & PUBLIC or flags & (FINAL | STATIC | PRIVATE):
                issues.append({"code": "HOST_METHOD_NOT_OVERRIDABLE", "owner": owner,
                               "name": name, "descriptor": descriptor, "accessFlags": flags})
    return issues


def verify_core_host_extensibility(path: Path) -> dict:
    issues = core_host_issues(read_archive(path))
    if issues:
        first = issues[0]
        raise BinaryCompatibilityRejected("Core extension ABI is not overridable: " + json.dumps(first))
    return {"extensibleHostClassesChecked": 2, "overridableHostMethodsChecked": 18}


def typed_provider_issues(core: DexImage) -> list[dict]:
    owner = "Ldev/omniflow/omniflow/ZipModuleProviderEntrypointV1;"
    returns = {"createMediaCapabilityPort": "MediaCapabilityPort", "createAiDraftPort": "RouterAiDraftPort",
               "createNoteCapturePort": "RouterNoteCapturePort", "createHomeProjectionPort": "HomeProjectionPort",
               "createTodoSearchPort": "NativeTodoSearchPort", "createTodoHomePort": "TodoHomeSourcePort"}
    signatures = {name: "()Ldev/omniflow/omniflow/" + target + ";" for name, target in returns.items()}
    signatures["createWorkspaceBridge"] = "(Landroid/app/Activity;Lio/flutter/plugin/common/BinaryMessenger;)Ldev/omniflow/omniflow/WorkspaceFeatureBridge;"
    issues = []
    for name, desc in signatures.items():
        for defining, signature, static in ((owner, desc, False), (owner[:-1] + "$DefaultImpls;", "(" + owner + desc[1:], True)):
            member = defining, name, signature
            flags = core.methods.get(member, 0)
            if not flags & PUBLIC or bool(flags & STATIC) != static or (not static and flags & FINAL):
                issues.append({"code": "TYPED_PROVIDER_ABI_INVALID", "member": member, "accessFlags": flags})
    return issues


def inspect_pair(core: DexImage, module: DexImage, *, check_host_contract: bool = True) -> dict:
    classes = {**core.classes, **module.classes}
    issues = core_host_issues(core) + typed_provider_issues(core) if check_host_contract else []
    deferred, resolved = set(), set()

    def ancestors(owner: str, seen: set[str] | None = None):
        seen = set() if seen is None else seen
        if owner in seen:
            return
        seen.add(owner)
        for parent in classes.get(owner, (0, ()))[1]:
            yield parent
            yield from ancestors(parent, seen)

    def resolve(member: Member, definitions: dict[Member, int]):
        owner, name, descriptor = member
        for declaring in (owner, *ancestors(owner)):
            key = declaring, name, descriptor
            if key in definitions:
                return key, definitions[key]
            if name in ("<init>", "<clinit>"):
                break
        return None

    def relevant(owner: str) -> bool:
        return owner.startswith(SHARED) and owner not in module.classes

    # Same nominal Java package is not the same runtime package across loaders.
    def check_access(caller: str, member: Member, found) -> None:
        owner = member[0]
        if owner in core.classes and not core.classes[owner][0] & PUBLIC:
            issues.append({"code": "INACCESSIBLE_CLASS", "caller": caller, "class": owner})
        key, flags = found
        if flags & PUBLIC:
            return
        if flags & PROTECTED and key[0] in set(ancestors(caller)):
            return  # Receiver-flow checking is explicitly outside this gate.
        issues.append({"code": "INACCESSIBLE_MEMBER", "caller": caller, "member": key, "accessFlags": flags})

    for child, (_, parents) in module.classes.items():
        for parent in parents:
            if parent in core.classes:
                flags = core.classes[parent][0]
                if not flags & PUBLIC:
                    issues.append({"code": "INACCESSIBLE_PARENT", "child": child, "parent": parent, "accessFlags": flags})
                if flags & FINAL:
                    issues.append({"code": "FINAL_PARENT", "child": child, "parent": parent, "accessFlags": flags})
    for member, flags in module.methods.items():
        if member[1].startswith("<") or flags & (STATIC | PRIVATE):
            continue
        for parent in ancestors(member[0]):
            key = parent, member[1], member[2]
            inherited = core.methods.get(key)
            if inherited is not None and not inherited & (PRIVATE | STATIC):
                if inherited & FINAL:
                    issues.append({"code": "OVERRIDES_FINAL_CORE_METHOD", "child": member[0], "member": key, "accessFlags": inherited})
                break

    for kind, refs, definitions in (("method", module.method_refs, core.methods), ("field", module.field_refs, core.fields)):
        for member in refs:
            if not relevant(member[0]):
                continue
            if member[0] not in core.classes:
                issues.append({"code": "MISSING_SHARED_CLASS", "member": member})
                continue
            found = resolve(member, definitions)
            if found:
                resolved.add((kind, member))
            elif any(is_platform(parent) for parent in ancestors(member[0])):
                deferred.add((kind, member))
            else:
                issues.append({"code": "MISSING_SHARED_MEMBER", "member": member})

    for caller, kind, member, opcode in sorted(module.uses):
        if not relevant(member[0]):
            continue
        found = resolve(member, core.methods if kind == "method" else core.fields)
        if found is None:
            continue
        check_access(caller, member, found)
        expected_static = opcode in (0x71, 0x77) if kind == "method" else 0x60 <= opcode <= 0x6d
        if bool(found[1] & STATIC) != expected_static:
            issues.append({"code": "STATIC_INSTANCE_MISMATCH", "caller": caller, "member": member,
                           "opcode": hex(opcode), "accessFlags": found[1]})
        if kind == "method" and opcode in (0x72, 0x78) and not core.classes.get(member[0], (0, ()))[0] & INTERFACE:
            issues.append({"code": "INVOKE_INTERFACE_ON_CLASS", "caller": caller, "member": member})
    for caller, owner in sorted(module.type_uses):
        if relevant(owner) and owner in core.classes and not core.classes[owner][0] & PUBLIC:
            issues.append({"code": "INACCESSIBLE_CLASS", "caller": caller, "class": owner})
    unique = {json.dumps(issue, sort_keys=True): issue for issue in issues}
    return {"compatible": not unique, "issues": list(unique.values()),
            "resolvedSharedMembers": len(resolved), "platformDeferredMembers": len(deferred),
            "platformDeferred": [{"kind": kind, "member": member} for kind, member in sorted(deferred)],
            "typedProviderMembersChecked": 14 if check_host_contract else 0,
            "overridableHostMethodsChecked": 18 if check_host_contract else 0}


def verify(core: Path, module: Path) -> dict:
    return {"schemaVersion": 1, "core": str(core), "module": str(module),
            "coreSha256": hashlib.sha256(core.read_bytes()).hexdigest(),
            "moduleSha256": hashlib.sha256(module.read_bytes()).hexdigest(),
            "scope": "DEX signatures/access/inheritance/invoke kinds; no ART or signature execution",
            **inspect_pair(read_archive(core), read_archive(module))}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "module", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    try:
        result = verify(args.core, args.module)
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("ZIP_BINARY_" + ("VERIFIED" if result["compatible"] else "REJECTED") +
              ": " + str(len(result["issues"])) + " issues; ART NOT RUN")
        return 0 if result["compatible"] else 2
    except (BinaryCompatibilityRejected, OSError, zipfile.BadZipFile) as exc:
        print("ZIP_BINARY_REJECTED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
