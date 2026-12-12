"""Media ZIP packaging tests: bounded dependency closure and no Core class leakage.

These are SDK-independent fixtures. They do not claim D8, signing, ART or
MediaSessionService was exercised on an Android device.
"""
from __future__ import annotations

from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import zipfile

from package_media_zip import (
    CORE_ONLY, NS, OWNED, REQUIRED_RUNTIME, SUFFIX_RESOURCE,
    MediaZipRejected, dependency_inventory, package,
)


def write_jar(path: Path, classes: set[str], resources: dict[str, bytes] | None = None):
    with zipfile.ZipFile(path, "w") as jar:
        for name in sorted(classes):
            jar.writestr(name, b"\xca\xfe\xba\xbe")
        for name, value in (resources or {}).items():
            jar.writestr(name, value)


def write_aar(path: Path, classes: set[str]):
    jar_data = BytesIO()
    with zipfile.ZipFile(jar_data, "w") as jar:
        for name in classes:
            jar.writestr(name, b"\xca\xfe\xba\xbe")
    with zipfile.ZipFile(path, "w") as aar:
        aar.writestr("classes.jar", jar_data.getvalue())


class MediaZipPackageTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.media = root / "media.aar"
        self.core = root / "core.aar"
        self.jars = root / "runtime"
        self.jars.mkdir()
        self.d8 = root / "r8.jar"
        self.android = root / "android.jar"
        self.d8.write_bytes(b"jdk")
        self.android.write_bytes(b"android")
        self.output = root / "media.zip"
        self.core_classes = {NS + name + ".class" for name in CORE_ONLY}
        self.media_classes = {NS + name + ".class" for name in OWNED}
        write_aar(self.core, self.core_classes)
        write_aar(self.media, self.media_classes)

    def runtime(self, *, classes=None, public_suffix=False):
        content = REQUIRED_RUNTIME if classes is None else classes
        assets = {SUFFIX_RESOURCE: b"public suffix"} if public_suffix else {}
        write_jar(self.jars / "runtime.jar", set(content), assets)

    def test_required_media3_and_guava_closure(self):
        self.runtime(classes=REQUIRED_RUNTIME - {
            "com/google/common/util/concurrent/ListenableFuture.class"})
        with self.assertRaisesRegex(MediaZipRejected, "Media3/Guava"):
            dependency_inventory(self.jars, self.core_classes, self.media_classes)

    def test_dependency_cannot_duplicate_core_abi(self):
        self.runtime(classes=REQUIRED_RUNTIME | {NS + "ZipMediaEntrypoint.class"})
        with self.assertRaisesRegex(MediaZipRejected, "Core-owned"):
            dependency_inventory(self.jars, self.core_classes, self.media_classes)

    def test_dependency_cannot_duplicate_media_implementation(self):
        self.runtime(classes=REQUIRED_RUNTIME | {NS + "MediaZipEntry.class"})
        with self.assertRaisesRegex(MediaZipRejected, "Duplicate"):
            dependency_inventory(self.jars, self.core_classes, self.media_classes)

    def test_resolves_exact_runtime_and_only_supported_extra_asset(self):
        self.runtime(public_suffix=True)
        paths, assets = dependency_inventory(
            self.jars, self.core_classes, self.media_classes)
        self.assertEqual(len(paths), 1)
        self.assertEqual(assets, {SUFFIX_RESOURCE: b"public suffix"})

    def test_bad_dependency_archive_does_not_continue(self):
        (self.jars / "bad.jar").write_bytes(b"not a jar")
        with self.assertRaisesRegex(MediaZipRejected, "Invalid runtime"):
            dependency_inventory(self.jars, self.core_classes, self.media_classes)

    def test_d8_multidex_is_rejected_not_silently_repackaged(self):
        self.runtime()
        def multi(args, check):
            folder = Path(args[args.index("--output") + 1])
            (folder / "classes.dex").write_bytes(b"dex\n035\0" + bytes(128))
            (folder / "classes2.dex").write_bytes(b"dex\n035\0" + bytes(128))
        with mock.patch("package_media_zip.subprocess.run", side_effect=multi):
            with self.assertRaisesRegex(MediaZipRejected, "multidex"):
                package(self.media, self.core, self.jars, self.android,
                        self.d8, self.output, 1)
        self.assertFalse(self.output.exists())

    def test_candidate_requires_static_classes_and_is_never_marked_installable(self):
        self.runtime()
        defs = {"L" + NS + name + ";" for name in OWNED}
        defs |= {"L" + name.removesuffix(".class") + ";" for name in REQUIRED_RUNTIME}
        def single(args, check):
            folder = Path(args[args.index("--output") + 1])
            (folder / "classes.dex").write_bytes(b"dex\n035\0" + bytes(128))
        def bundled(dex, output, **kwargs):
            self.assertEqual(kwargs["module"], "media")
            self.assertEqual(kwargs["min_core"], 13)
            self.assertEqual(kwargs["version"], 1)
            output.write_bytes(b"synthetic unsigned fixture")
            return {"unsigned": True}
        with (mock.patch("package_media_zip.subprocess.run", side_effect=single),
              mock.patch("package_media_zip.dex_class_definitions", return_value=defs),
              mock.patch("package_media_zip.build_zip", side_effect=bundled)):
            result = package(self.media, self.core, self.jars, self.android,
                             self.d8, self.output, 1)
        self.assertTrue(result["unsigned"])
        self.assertFalse(result["mediaZipInstallable"])
        self.assertFalse(result["deviceTested"])

    def test_preexisting_output_cannot_be_overwritten(self):
        self.runtime()
        self.output.write_bytes(b"do-not-delete")
        with self.assertRaisesRegex(MediaZipRejected, "exists"):
            package(self.media, self.core, self.jars, self.android,
                    self.d8, self.output, 1)
        self.assertEqual(self.output.read_bytes(), b"do-not-delete")

    def test_v2_requires_complete_resource_binding(self):
        with self.assertRaisesRegex(MediaZipRejected, "APK-bound"):
            package(self.media, self.core, self.jars, self.android, self.d8, self.output, 2)
        with self.assertRaisesRegex(MediaZipRejected, "Incomplete"):
            package(self.media, self.core, self.jars, self.android, self.d8, self.output, 2,
                    core_apk=self.core)

    def test_v2_replaces_private_r_classes_and_requires_core15(self):
        self.runtime(classes=REQUIRED_RUNTIME | {"androidx/core/R$styleable.class"})
        bound_jar = self.jars.parent / "bound.jar"
        write_jar(bound_jar, {"androidx/core/R$styleable.class",
                             NS + "MediaResourceContract.class"})
        contract = self.jars.parent / "contract.json"
        contract.write_bytes(b"signed resource contract")
        defs = {"L" + NS + name + ";" for name in OWNED}
        defs |= {"L" + name.removesuffix(".class") + ";" for name in REQUIRED_RUNTIME}
        defs.add("L" + NS + "MediaResourceContract;")
        def compile_fixture(args, check):
            runtime = next(Path(p) for p in args if str(p).endswith("runtime.jar"))
            with zipfile.ZipFile(runtime) as jar:
                self.assertNotIn("androidx/core/R$styleable.class", jar.namelist())
            folder = Path(args[args.index("--output") + 1])
            (folder / "classes.dex").write_bytes(b"dex\n035\0" + bytes(128))
        def bundled(dex, output, **kwargs):
            self.assertEqual(15, kwargs["min_core"])
            self.assertEqual(contract.read_bytes(), kwargs["resources"]["assets/media/host-resource-contract.json"])
            return {"unsigned": True}
        with (mock.patch("package_media_zip.verify_binding", return_value={"bindings": [{"package": "androidx.core"}]}),
              mock.patch("package_media_zip.verify_runtime_inputs") as proof,
              mock.patch("package_media_zip.subprocess.run", side_effect=compile_fixture),
              mock.patch("package_media_zip.dex_class_definitions", return_value=defs),
              mock.patch("package_media_zip.build_zip", side_effect=bundled)):
            result = package(self.media, self.core, self.jars, self.android, self.d8, self.output, 2,
                             core_apk=self.core, resource_jar=bound_jar, resource_contract=contract)
        proof.assert_called_once()
        self.assertTrue(result["resourceIdMappingBound"])
        self.assertFalse(result["deviceTested"])


if __name__ == "__main__":
    unittest.main()
