#!/usr/bin/env python3
"""Package only the native Actions ZIP class set; output is UNSIGNED.

Usage is via scripts/build_actions_zip.ps1. Never put Core ABI, ActionBridge,
Flutter/Dart, AI planner, or Android business writers in the optional ZIP.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile

from zip_probe_bundle import build
from verify_module_artifact import dex_class_definitions


class ActionsZipPackagingError(ValueError):
    pass


def _jar_bytes(aar: Path) -> bytes:
    with zipfile.ZipFile(aar) as source:
        return source.read("classes.jar")


def package(feature: Path, core: Path, android_jar: Path, d8: Path,
            output: Path, version: int) -> dict:
    if output.exists() or version < 1 or not android_jar.is_file():
        raise ActionsZipPackagingError("Output must be fresh; SDK and version required")
    with tempfile.TemporaryDirectory(prefix="omniflow-actions-zip-") as name:
        temp = Path(name)
        feature_jar = temp / "actions.jar"
        core_jar = temp / "core.jar"
        feature_jar.write_bytes(_jar_bytes(feature))
        core_jar.write_bytes(_jar_bytes(core))
        with zipfile.ZipFile(feature_jar) as jar:
            names = jar.namelist()
            if not any(n.startswith("dev/omniflow/actions/") for n in names):
                raise ActionsZipPackagingError("Actions implementation missing")
            banned = ("dev/omniflow/omniflow/", "io/flutter/", "androidx/media3/",
                      "dev/omniflow/ai/")
            if any(n.startswith(banned) for n in names):
                raise ActionsZipPackagingError("Feature AAR contains Core, AI or Media classes")
            if "dev/omniflow/modules/HostedModuleEntry.class" not in names:
                raise ActionsZipPackagingError("Fixed Core entry class missing")
        dex_dir = temp / "dex"
        dex_dir.mkdir()
        command = (
            ["java", "-cp", str(d8), "com.android.tools.r8.D8"]
            if d8.suffix.lower() == ".jar" else [str(d8)]
        )
        subprocess.run([
            *command, "--min-api", "24", "--lib", str(android_jar),
            "--classpath", str(core_jar), "--output", str(dex_dir),
            str(feature_jar)
        ], check=True)
        dex_files = list(dex_dir.iterdir())
        if len(dex_files) != 1 or dex_files[0].name != "classes.dex":
            raise ActionsZipPackagingError("Expected one bounded DEX")
        classes = dex_class_definitions(dex_files[0].read_bytes())
        expected = {
            "Ldev/omniflow/modules/HostedModuleEntry;",
            "Ldev/omniflow/actions/ActionsZipScreen;",
            "Ldev/omniflow/actions/ActionsZipPolicy;",
            "Ldev/omniflow/actions/ActionsZipStore;",
            "Ldev/omniflow/actions/ActionsZipExecutor;",
        }
        forbidden = {
            "Ldev/omniflow/omniflow/HostedModuleScreen;",
            "Ldev/omniflow/omniflow/ModuleHostActivity;",
            "Ldev/omniflow/omniflow/ActionBridge;",
            "Ldev/omniflow/omniflow/MainActivity;",
        }
        if not expected.issubset(classes) or classes.intersection(forbidden):
            raise ActionsZipPackagingError("Missing ZIP classes or Core implementation leaked")
        if any("ActionAiPlanner" in c or "/ai/" in c for c in classes):
            raise ActionsZipPackagingError("AI classes cannot be part of Actions ZIP")
        return build(dex_files[0], output, version=version,
                     min_core=13, module="actions")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("feature", "core", "android-jar", "d8", "output"):
        p.add_argument("--" + key, type=Path, required=True)
    p.add_argument("--version", type=int, default=1)
    x = p.parse_args()
    try:
        print(package(x.feature, x.core, x.android_jar, x.d8, x.output, x.version))
    except (ActionsZipPackagingError, ValueError, OSError, subprocess.CalledProcessError) as err:
        p.exit(2, "ACTIONS_ZIP_REJECTED: " + str(err) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
