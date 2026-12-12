"""DEX flag/inheritance and instruction regressions, independent of Android."""
from __future__ import annotations

from pathlib import Path
import re
import struct
import tempfile
import unittest
import zipfile

from verify_zip_binary_compatibility import (
    BinaryCompatibilityRejected, DexImage, FINAL, INTERFACE, PRIVATE, PROTECTED,
    PUBLIC, STATIC, LIFECYCLE, core_host_issues, inspect_pair, parse_dex,
    read_archive, typed_provider_issues, verify_core_host_extensibility, is_platform,
)

HOST = "Ldev/omniflow/omniflow/Host;"
CHILD = "Ldev/omniflow/omniflow/ExternalChild;"
OTHER = "Ldev/omniflow/omniflow/Other;"
OBJECT = "Ljava/lang/Object;"
METHOD = (HOST, "onCreate", "()V")
CALLER = (CHILD, "call", "()V")


def encode_dex(image: DexImage) -> bytes:
    """Encode actual class_data flags and invoke/field instructions for fixtures.

    It deliberately omits checksums and the map list; this parser tests linkage
    tables, not full ART validity. Real artifact tests use the Android-built DEX.
    """
    methods = sorted(set(image.methods) | image.method_refs | {u[2] for u in image.uses if u[1] == "method"})
    fields = sorted(set(image.fields) | image.field_refs | {u[2] for u in image.uses if u[1] == "field"})
    protos = sorted({m[2] for m in methods})
    desc_types = lambda value: re.findall(r"\[*(?:L[^;]+;|[VZBCSIFJD])", value)
    all_types = set(image.classes) | {p for _, parents in image.classes.values() for p in parents}
    for owner, _, desc in methods + fields:
        all_types.add(owner)
        all_types.update(desc_types(desc))
    types = sorted(all_types)
    strings = sorted(set(types) | {m[1] for m in methods + fields} | {"V"})
    string_off = 112
    type_off = string_off + len(strings) * 4
    proto_off = type_off + len(types) * 4
    field_off = proto_off + len(protos) * 12
    method_off = field_off + len(fields) * 8
    class_off = method_off + len(methods) * 8
    data = bytearray(class_off + len(image.classes) * 32)
    data[:8] = b"dex\n035\x00"
    put = lambda at, value: struct.pack_into("<I", data, at, value)

    def uleb(value):
        output = bytearray()
        while value >= 128:
            output.append((value & 127) | 128)
            value >>= 7
        return output + bytes([value])

    def align():
        data.extend(b"\0" * ((-len(data)) % 4))

    def type_list(values):
        if not values:
            return 0
        align()
        at = len(data)
        data.extend(struct.pack("<I", len(values)))
        for value in values:
            data.extend(struct.pack("<H", types.index(value)))
        return at

    for i, text in enumerate(strings):
        put(string_off + i * 4, len(data))
        data.extend(uleb(len(text)) + text.encode() + b"\0")
    for i, name in enumerate(types):
        put(type_off + i * 4, strings.index(name))
    for i, proto in enumerate(protos):
        args, return_type = proto[1:].split(")")
        at = proto_off + i * 12
        put(at, strings.index("V"))
        put(at + 4, types.index(return_type))
        put(at + 8, type_list(desc_types(args)))
    for i, (owner, name, desc) in enumerate(fields):
        struct.pack_into("<HHI", data, field_off + i * 8, types.index(owner), types.index(desc), strings.index(name))
    for i, (owner, name, desc) in enumerate(methods):
        struct.pack_into("<HHI", data, method_off + i * 8, types.index(owner), protos.index(desc), strings.index(name))
    for i, (owner, (flags, parents)) in enumerate(sorted(image.classes.items())):
        at = class_off + i * 32
        put(at, types.index(owner))
        put(at + 4, flags)
        put(at + 8, types.index(parents[0]) if parents else 0xffffffff)
        put(at + 12, type_list(parents[1:]))
        declared_fields = [m for m in fields if m[0] == owner and m in image.fields]
        declared_methods = [m for m in methods if m[0] == owner and m in image.methods]
        groups = [[m for m in declared_fields if bool(image.fields[m] & STATIC) == static] for static in (True, False)]
        groups += [[m for m in declared_methods if bool(image.methods[m] & (STATIC | PRIVATE) or m[1].startswith("<")) == direct] for direct in (True, False)]
        code_offsets = {}
        for method in declared_methods:
            calls = [u for u in sorted(image.uses) if u[0] == owner]
            if not calls:
                continue
            units = []
            for _, kind, target, opcode in calls:
                units.extend([opcode, (methods if kind == "method" else fields).index(target)])
                if kind == "method":
                    units.append(0)
            units.append(0x0e)
            align()
            code_offsets[method] = len(data)
            data.extend(struct.pack("<HHHHII", 4, 0, 4, 0, 0, len(units)))
            data.extend(struct.pack("<" + "H" * len(units), *units))
        put(at + 24, len(data))
        for group in groups:
            data.extend(uleb(len(group)))
        for number, group in enumerate(groups):
            last = 0
            for member in group:
                is_method = number >= 2
                index = (methods if is_method else fields).index(member)
                data.extend(uleb(index - last))
                last = index
                data.extend(uleb((image.methods if is_method else image.fields)[member]))
                if is_method:
                    data.extend(uleb(code_offsets.get(member, 0)))
    for at, value in ((32, len(data)), (36, 112), (40, 0x12345678),
                      (56, len(strings)), (60, string_off), (64, len(types)), (68, type_off),
                      (72, len(protos)), (76, proto_off), (80, len(fields)), (84, field_off),
                      (88, len(methods)), (92, method_off), (96, len(image.classes)), (100, class_off)):
        put(at, value)
    return bytes(data)


class BinaryCompatibilityTest(unittest.TestCase):
    def test_android_support_is_module_runtime_not_platform(self):
        self.assertFalse(is_platform("Landroid/support/v4/media/MediaBrowserCompat;"))
        self.assertTrue(is_platform("Landroid/media/MediaCodec;"))
        for owner in ("Landroidx/core/content/ContextCompat;", "Landroid/support/v4/os/ResultReceiver;"):
            target = (owner, "missing", "()V")
            module = DexImage(method_refs={target})
            result = inspect_pair(DexImage(), module, check_host_contract=False)
            self.assertTrue(any(issue["code"] == "MISSING_SHARED_CLASS" for issue in result["issues"]))

    def pair(self, method_flags=PUBLIC, host_flags=PUBLIC, *, child_parent=HOST):
        core = DexImage(classes={HOST: (host_flags, (OBJECT,))}, methods={METHOD: method_flags})
        module = DexImage(classes={CHILD: (PUBLIC, (child_parent,))},
                          methods={(CHILD, METHOD[1], METHOD[2]): PUBLIC}, method_refs={METHOD})
        return parse_dex(encode_dex(core)), parse_dex(encode_dex(module))

    def codes(self, core, module):
        return {item["code"] for item in inspect_pair(core, module, check_host_contract=False)["issues"]}

    def test_open_external_override_is_accepted_and_final_parent_method_rejected(self):
        self.assertEqual(self.codes(*self.pair()), set())
        self.assertIn("OVERRIDES_FINAL_CORE_METHOD", self.codes(*self.pair(PUBLIC | FINAL)))

    def test_final_or_inaccessible_parent_class_is_rejected(self):
        self.assertIn("FINAL_PARENT", self.codes(*self.pair(host_flags=PUBLIC | FINAL)))
        self.assertIn("INACCESSIBLE_PARENT", self.codes(*self.pair(host_flags=0)))

    def test_indirect_override_is_checked(self):
        core, module = self.pair(PUBLIC | FINAL)
        module.classes[CHILD] = (PUBLIC, (OTHER,))
        module.classes[OTHER] = (PUBLIC, (HOST,))
        self.assertIn("OVERRIDES_FINAL_CORE_METHOD", self.codes(core, module))

    def test_same_package_is_not_accessible_across_classloaders(self):
        for flags in (0, PRIVATE):
            core, module = self.pair(flags)
            module.uses.add((CHILD, "method", METHOD, 0x6e))
            self.assertIn("INACCESSIBLE_MEMBER", self.codes(core, module))

    def test_protected_call_requires_subclass(self):
        core, module = self.pair(PROTECTED)
        module.uses.add((CHILD, "method", METHOD, 0x6f))
        self.assertEqual(self.codes(core, module), set())
        module.classes[CHILD] = (PUBLIC, (OBJECT,))
        self.assertIn("INACCESSIBLE_MEMBER", self.codes(core, module))

    def test_actual_invoke_opcode_detects_static_mismatch(self):
        core, module = self.pair(PUBLIC | STATIC)
        module.methods = {CALLER: PUBLIC}
        module.uses.add((CHILD, "method", METHOD, 0x6e))
        parsed = parse_dex(encode_dex(module))
        self.assertEqual(parsed.uses, module.uses)
        self.assertIn("STATIC_INSTANCE_MISMATCH", self.codes(core, parsed))
        module.uses = {(CHILD, "method", METHOD, 0x71)}
        self.assertNotIn("STATIC_INSTANCE_MISMATCH", self.codes(core, parse_dex(encode_dex(module))))

    def test_actual_field_opcode_detects_static_mismatch(self):
        core, module = self.pair()
        member = HOST, "answer", "I"
        core.fields[member] = PUBLIC | STATIC
        module.methods = {CALLER: PUBLIC}
        module.uses = {(CHILD, "field", member, 0x52)}
        self.assertIn("STATIC_INSTANCE_MISMATCH", self.codes(core, parse_dex(encode_dex(module))))

    def test_interface_invoke_on_class_rejected(self):
        core, module = self.pair()
        module.uses = {(CHILD, "method", METHOD, 0x72)}
        self.assertIn("INVOKE_INTERFACE_ON_CLASS", self.codes(core, module))
        core.classes[HOST] = (PUBLIC | INTERFACE, (OBJECT,))
        self.assertNotIn("INVOKE_INTERFACE_ON_CLASS", self.codes(core, module))

    def test_missing_member_and_platform_deferred_are_distinct(self):
        core, module = self.pair()
        core.methods.clear()
        result = inspect_pair(core, module, check_host_contract=False)
        self.assertEqual(result["platformDeferredMembers"], 1)
        core.classes[HOST] = (PUBLIC, ())
        self.assertIn("MISSING_SHARED_MEMBER", self.codes(core, module))

    def test_truncated_dex_fails_explicitly(self):
        data = encode_dex(self.pair()[0])
        with self.assertRaises(BinaryCompatibilityRejected):
            parse_dex(data[:-1])

    def test_host_contract_reads_real_encoded_method_flags(self):
        core = DexImage()
        for short in ("HostedBrowserScreen", "HostedModuleScreen"):
            owner = "Ldev/omniflow/omniflow/" + short + ";"
            core.classes[owner] = PUBLIC | 0x400, (OBJECT,)
            core.methods.update({(owner, name, desc): PUBLIC for name, desc in LIFECYCLE.items()})
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "core.apk"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("classes.dex", encode_dex(core))
            self.assertEqual(verify_core_host_extensibility(path)["overridableHostMethodsChecked"], 18)
            core.methods = {member: flags | FINAL for member, flags in core.methods.items()}
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("classes.dex", encode_dex(core))
            self.assertEqual(len(core_host_issues(read_archive(path))), 18)
            with self.assertRaisesRegex(BinaryCompatibilityRejected, "not overridable"):
                verify_core_host_extensibility(path)

    def test_typed_provider_absent_is_not_reported_as_compatible(self):
        self.assertEqual(len(typed_provider_issues(DexImage())), 14)


if __name__ == "__main__":
    unittest.main()
