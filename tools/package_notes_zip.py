#!/usr/bin/env python3
"""Package a Notes-only Android feature AAR as an unsigned Core 13 hosted ZIP.

Use the independent Core + Notes staging output. The final JAR must be signed
with the *installed* Core APK certificate by build_notes_zip.ps1. This tool
never manufactures a signature, copies a Core class or embeds Dart AOT.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build

ENTRY = "Ldev/omniflow/modules/HostedModuleEntry;"
REQUIRED = {
    ENTRY,
    "Ldev/omniflow/modules/NotesHostedScreen;",
    "Ldev/omniflow/modules/NotesIndexJob;",
    "Ldev/omniflow/omniflow/content/DocumentsWorkspace;",
    "Ldev/omniflow/omniflow/content/RouterNoteCaptureAdapter;",
}
FORBIDDEN = {
    "Ldev/omniflow/omniflow/ModuleHostActivity;",
    "Ldev/omniflow/omniflow/HostedModuleScreen;",
    "Ldev/omniflow/omniflow/ZipHostedModuleEntrypointV1;",
    "Ldev/omniflow/omniflow/ZipModuleProviderEntrypointV1;",
    "Ldev/omniflow/omniflow/OptionalFeaturePorts;",
}


def inspect_definitions(classes: set[str]) -> None:
    missing = REQUIRED - classes
    if missing:
        raise ValueError("Missing Notes ZIP entry / writer: " + ", ".join(sorted(missing)))
    shared = FORBIDDEN & classes
    if shared:
        raise ValueError("Core ABI packaged into Notes DEX: " + ", ".join(sorted(shared)))
    if any(c.startswith((
        "Landroidx/room/", "Lio/flutter/", "Ldev/omniflow/omniflow/Browser",
        "Ldev/omniflow/omniflow/Media", "Ldev/omniflow/omniflow/Todo",
    )) for c in classes):
        raise ValueError("Notes ZIP contains a foreign or shared implementation")


def package(feature: Path, core: Path, android_jar: Path, d8: Path,
            output: Path, version: int) -> dict:
    for artifact in (feature, core, android_jar, d8):
        if not artifact.is_file():
            raise ValueError("Required build input not found: " + str(artifact))
    if output.exists():
        raise ValueError("Output already exists")
    with TemporaryDirectory(prefix="omniflow-notes-dex-") as directory:
        work = Path(directory)
        with zipfile.ZipFile(feature) as archive:
            (work / "feature.jar").write_bytes(archive.read("classes.jar"))
        with zipfile.ZipFile(core) as archive:
            (work / "core.jar").write_bytes(archive.read("classes.jar"))
        dest = work / "dex"
        dest.mkdir()
        executable = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                      if d8.suffix.lower() == ".jar" else [str(d8)])
        subprocess.run(
            [*executable, "--min-api", "24", "--lib", str(android_jar),
             "--classpath", str(work / "core.jar"),
             "--output", str(dest), str(work / "feature.jar")],
            check=True,
        )
        generated = sorted(p.name for p in dest.iterdir())
        if generated != ["classes.dex"]:
            raise ValueError("Core 13 requires one Notes DEX without extra payloads")
        inspect_definitions(dex_class_definitions((dest / "classes.dex").read_bytes()))
        return build(dest / "classes.dex", output, version=version,
                     min_core=13, module="notes")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("feature", "core", "android-jar", "d8", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--version", type=int, default=1)
    args = parser.parse_args()
    print(package(args.feature, args.core, args.android_jar,
                  args.d8, args.output, args.version))


if __name__ == "__main__":
    main()
