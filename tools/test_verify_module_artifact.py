"""Exercise implemented DEX classes, source drift and separate AAR ownership."""
from __future__ import annotations

import io
import json
from pathlib import Path
import shutil
import struct
import tempfile
import unittest
import zipfile

from verify_module_artifact import (ArtifactRejected, dex_class_definitions,
                                    jvm_class_definition, verify)


CORE = "Ldev/omniflow/omniflow/CoreApi;"
BROWSER = "Ldev/omniflow/omniflow/BrowserApi;"
MEDIA = "Ldev/omniflow/omniflow/MediaApi;"


def dex(defined: list[str], references: list[str] | None = None) -> bytes:
    """Minimal bounded DEX tables: string/type references need not be defined."""
    strings = list(dict.fromkeys(defined + (references or [])))
    string_offset = 112
    type_offset = string_offset + len(strings) * 4
    class_offset = type_offset + len(strings) * 4
    data_offset = class_offset + len(defined) * 32
    data = bytearray(data_offset)
    data[:8] = b"dex\n035\x00"
    put = lambda offset, value: struct.pack_into("<I", data, offset, value)
    for index, text in enumerate(strings):
        if len(text) > 127:
            raise ValueError("Fixture descriptor must fit one ULEB128 byte")
        put(string_offset + index * 4, len(data))
        data.extend(bytes([len(text)]) + text.encode() + b"\x00")
        put(type_offset + index * 4, index)
    for index, text in enumerate(defined):
        put(class_offset + index * 32, strings.index(text))
    for offset, value in ((32, len(data)), (36, 112), (40, 0x12345678),
                          (56, len(strings)), (60, string_offset),
                          (64, len(strings)), (68, type_offset),
                          (96, len(defined)), (100, class_offset),
                          (104, len(data) - data_offset), (108, data_offset)):
        put(offset, value)
    return bytes(data)


def write_json(path: Path, value: object) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value), encoding="utf-8")


def jvm(descriptor: str, reference: str | None = None,
        metadata: bytes | None = None) -> bytes:
    names = [descriptor[1:-1]] + ([] if reference is None else [reference[1:-1]])
    pool = bytearray()
    for index, name in enumerate(names):
        encoded = name.encode()
        pool.extend(b"\x01" + struct.pack(">H", len(encoded)) + encoded)
        pool.extend(b"\x07" + struct.pack(">H", index * 2 + 1))
    if metadata is not None:
        pool.extend(b"\x01" + struct.pack(">H", len(metadata)) + metadata)
    return (b"\xca\xfe\xba\xbe\x00\x00\x00\x34" +
            struct.pack(">H", len(names) * 2 + 1 + (metadata is not None)) + pool +
            struct.pack(">7H", 0x21, 2, 0, 0, 0, 0, 0))


def aar(path: Path, classes: list[str] | None) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("AndroidManifest.xml", "<manifest />")
        if classes is not None:
            jar_data = io.BytesIO()
            with zipfile.ZipFile(jar_data, "w") as jar:
                for name in classes:
                    jar.writestr(name[1:-1] + ".class", jvm(name))
            archive.writestr("classes.jar", jar_data.getvalue())


class VerifyModuleArtifactTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name) / "repo"
        self.project = Path(self.temporary.name) / "stage"
        self.root.mkdir()
        self.project.mkdir()
        self.owners = {
            "lib/main_core.dart": "core",
            "native/android/CoreApi.kt": "core",
            "native/android/BrowserApi.kt": "browser",
            "native/android/MediaApi.kt": "media",
        }
        for path, text in {
            "lib/main_core.dart": "void main() {}\n",
            "native/android/CoreApi.kt": "package dev.omniflow.omniflow\nclass CoreApi\n",
            "native/android/BrowserApi.kt": "package dev.omniflow.omniflow\nclass BrowserApi\n",
            "native/android/MediaApi.kt": "package dev.omniflow.omniflow\nclass MediaApi\n",
        }.items():
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text, encoding="utf-8")
        write_json(self.root / "modules/source_owners.json",
                   {"schemaVersion": 1, "sources": self.owners})
        write_json(self.root / "modules/catalog.json", {
            "schemaVersion": 1, "core": {"id": "core", "capabilities": []},
            "modules": [{"id": name, "capabilities": [name + ".open"]}
                        for name in ("browser", "media", "rss")],
        })
        for module in ("core", "browser", "media", "rss"):
            write_json(self.root / "modules/build_profiles" / (module + ".json"),
                       self.profile(module))
            template = self.root / "modules/flutter_entries" / (module + ".dart")
            template.parent.mkdir(parents=True, exist_ok=True)
            template.write_text("void main() {}\n", encoding="utf-8")

    @staticmethod
    def profile(module):
        return {"schemaVersion": 1, "profile": module,
                "installedModules": [] if module == "core" else [module]}

    def build_fixture(self, module="browser"):
        selected = {"core", module}
        paths = sorted(path for path, owner in self.owners.items() if owner in selected)
        for relative in paths:
            if relative.startswith("lib/"):
                target = self.project / relative
            else:
                unit = "core" if self.owners[relative] == "core" else "feature"
                target = (self.project / "android" / unit /
                          "src/main/kotlin/dev/omniflow/omniflow" /
                          relative.removeprefix("native/android/"))
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(self.root / relative, target)
        shutil.copyfile(self.root / "modules/flutter_entries" / (module + ".dart"),
                        self.project / "lib/main_module.dart")
        write_json(self.project / "MODULE_STAGE_STATUS.json", {
            "module": module, "sourcePaths": paths,
            "sourceCounts": {owner: sum(v == owner for v in self.owners.values())
                             for owner in sorted(selected)},
            "excludedSources": len(self.owners) - len(paths),
            "installedModules": [] if module == "core" else [module],
            "nativeCompilationUnits": ["core"] + ([] if module == "core" else ["feature"]),
            "dynamicSplit": False,
        })
        aar(self.project / "build/core/outputs/aar/core-debug.aar", [CORE])
        feature_classes = {"browser": [BROWSER], "media": [MEDIA]}.get(module)
        if module != "core":
            aar(self.project / "build/feature/outputs/aar/feature-debug.aar",
                feature_classes)
        definitions = [CORE] + (feature_classes or [])
        self.write_apk(module, definitions)

    def write_apk(self, module, definitions, profile=None):
        target = self.project / "build/app/outputs/flutter-apk/app-debug.apk"
        target.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(target, "w") as archive:
            archive.writestr("assets/omniflow/module_profile.json",
                             json.dumps(profile or self.profile(module)))
            archive.writestr("classes.dex", dex(definitions,
                             [MEDIA, "Landroidx/media3/ReferencedOnly;"]))

    def test_class_defs_do_not_count_reflection_strings_or_type_references(self):
        self.assertEqual(dex_class_definitions(dex([CORE], [MEDIA])), {CORE})
        self.build_fixture()
        result = verify(self.root, self.project, "browser")
        self.assertTrue(result["verified"], result["errors"])
        self.assertFalse(result["signatureVerified"])
        self.assertEqual(result["unselectedNativeClassLeaks"], [])

    def test_truncated_dex_table_is_rejected(self):
        broken = bytearray(dex([CORE]))
        struct.pack_into("<I", broken, 96, 100000)
        with self.assertRaises(ArtifactRejected):
            dex_class_definitions(bytes(broken))

    def test_aar_class_identity_comes_from_this_class_not_referenced_pool_entries(self):
        self.assertEqual(jvm_class_definition(jvm(CORE, MEDIA)), CORE)

    def test_modified_utf8_metadata_does_not_change_or_corrupt_class_identity(self):
        self.assertEqual(jvm_class_definition(jvm(CORE, metadata=b"\xc0\x80\x01")), CORE)

    def test_changed_staged_source_fails_even_with_valid_apk_and_aars(self):
        self.build_fixture()
        (self.project / "lib/main_core.dart").write_text("changed", encoding="utf-8")
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertIn("Missing or changed staged source: lib/main_core.dart", result["errors"])

    def test_unrelated_owner_inventory_change_does_not_invalidate_selected_binary(self):
        self.build_fixture()
        extra = "native/android/MediaExtra.kt"
        (self.root / extra).write_text("package dev.omniflow.omniflow\nclass MediaExtra\n", encoding="utf-8")
        self.owners[extra] = "media"
        write_json(self.root / "modules/source_owners.json", {
            "schemaVersion": 1, "sources": self.owners,
        })
        result = verify(self.root, self.project, "browser")
        self.assertTrue(result["verified"], result["errors"])
        self.assertNotEqual(result["sources"]["excludedSourcesAtStaging"],
                            result["sources"]["excludedSourcesInCurrentInventory"])

    def test_unselected_native_source_in_feature_directory_fails(self):
        self.build_fixture()
        target = self.project / "android/feature/src/main/kotlin/dev/omniflow/omniflow/MediaApi.kt"
        shutil.copyfile(self.root / "native/android/MediaApi.kt", target)
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertTrue(result["sources"]["unexpectedSources"])

    def test_actual_unselected_class_def_is_a_leak(self):
        self.build_fixture()
        self.write_apk("browser", [CORE, BROWSER, MEDIA])
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertEqual(result["unselectedNativeClassLeaks"][0]["owner"], "media")

    def test_aar_must_contain_only_its_own_implementation_and_synthetic_classes(self):
        self.build_fixture()
        path = self.project / "build/core/outputs/aar/core-debug.aar"
        aar(path, [CORE, CORE[:-1] + "$Nested;", MEDIA])
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertEqual(result["aars"][0]["foreignClasses"], [MEDIA])

    def test_browser_apk_must_not_implement_media3_classes(self):
        self.build_fixture()
        self.write_apk("browser", [CORE, BROWSER, "Landroidx/media3/Player;"])
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertEqual(result["forbiddenLibraryClasses"], ["Landroidx/media3/Player;"])

    def test_core_apk_must_not_implement_okhttp_or_room(self):
        self.build_fixture("core")
        self.write_apk("core", [CORE, "Lokhttp3/OkHttpClient;", "Landroidx/room/Room;"])
        result = verify(self.root, self.project, "core")
        self.assertFalse(result["verified"])
        self.assertEqual(result["forbiddenLibraryClasses"],
                         ["Landroidx/room/Room;", "Lokhttp3/OkHttpClient;"])

    def test_media_can_implement_its_media3_and_okhttp_dependencies(self):
        self.build_fixture("media")
        self.write_apk("media", [CORE, MEDIA, "Landroidx/media3/Player;",
                                 "Lokhttp3/OkHttpClient;"])
        result = verify(self.root, self.project, "media")
        self.assertTrue(result["verified"], result["errors"])

    def test_apk_profile_must_exactly_match_one_selected_module(self):
        self.build_fixture()
        self.write_apk("browser", [CORE, BROWSER],
                       {"schemaVersion": 1, "profile": "browser",
                        "installedModules": ["browser", "media"]})
        result = verify(self.root, self.project, "browser")
        self.assertFalse(result["verified"])
        self.assertTrue(any("module_profile" in message for message in result["errors"]))

    def test_pure_dart_feature_requires_aar_but_can_have_no_classes_jar(self):
        self.build_fixture("rss")
        result = verify(self.root, self.project, "rss")
        self.assertTrue(result["verified"], result["errors"])
        feature = result["aars"][1]
        self.assertTrue(feature["emptyNativeModule"])
        self.assertFalse(feature["classesJarPresent"])


if __name__ == "__main__":
    unittest.main()
