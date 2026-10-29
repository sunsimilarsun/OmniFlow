#!/usr/bin/env python3
"""Package the independently compiled Todo feature AAR as an UNSIGNED Core-13 ZIP.

The ZIP contains Todo's DEX ONLY. Core ABI and Flutter AOT are not duplicated.
The local release script must use jarsigner with the EXACT Core certificate.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build, BundleRejected


def package(feature: Path, core: Path, android_jar: Path, d8: Path,
            output: Path, version: int) -> dict:
    with tempfile.TemporaryDirectory(prefix="omniflow-todo-dex-") as directory:
        temp = Path(directory)
        for label, aar in (("todo", feature), ("core", core)):
            with zipfile.ZipFile(aar) as archive:
                (temp / (label + ".jar")).write_bytes(archive.read("classes.jar"))
        # Flutter MethodChannel and retired SQLite capture are compiled
        # for the full-shell AAR only. They are NOT part of the native ZIP.
        runtime_jar = temp / "todo-zip-runtime.jar"
        excluded = (
            "dev/omniflow/omniflow/TodoBridge",
            "dev/omniflow/omniflow/PortableTodoLegacySqliteCapture",
            "dev/omniflow/omniflow/PortableTodoLegacyAudit",
        )
        with zipfile.ZipFile(temp / "todo.jar") as source, zipfile.ZipFile(
            runtime_jar, "w", compression=zipfile.ZIP_DEFLATED
        ) as selected:
            for info in source.infolist():
                if any(info.filename == prefix + ".class" or
                       info.filename.startswith(prefix + "$") for prefix in excluded):
                    continue
                selected.writestr(info, source.read(info))
        target = temp / "dex"
        target.mkdir()
        tool = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                if d8.suffix == ".jar" else [str(d8)])
        subprocess.run([
            *tool, "--min-api", "24", "--lib", str(android_jar),
            "--classpath", str(temp / "core.jar"),
            "--output", str(target), str(runtime_jar),
        ], check=True)
        dex_files = sorted(target.glob("*.dex"))
        if [p.name for p in dex_files] != ["classes.dex"]:
            raise BundleRejected("Todo ZIP requires exactly one compiled DEX")
        classes = dex_class_definitions(dex_files[0].read_bytes())
        required = (
            "Ldev/omniflow/modules/HostedModuleEntry;",
            "Ldev/omniflow/omniflow/TodoHostedScreen;",
            "Ldev/omniflow/omniflow/TodoAlarmReceiver;",
            "Ldev/omniflow/omniflow/TodoStore;",
            "Ldev/omniflow/omniflow/NativeTodoSearchPortAdapter;",
            "Ldev/omniflow/omniflow/TodoHomeSourcePortAdapter;",
        )
        missing = [name for name in required if name not in classes]
        if missing:
            raise BundleRejected("Todo feature DEX is incomplete: " + ", ".join(missing))
        forbidden = (
            "Ldev/omniflow/omniflow/ModuleHostActivity;",
            "Ldev/omniflow/omniflow/ModuleHostContractV1;",
            "Ldev/omniflow/omniflow/ZipProbeRuntime;",
            "Ldev/omniflow/omniflow/ModuleHostService;",
            "Ldev/omniflow/omniflow/HostedModuleScreen;",
            "Ldev/omniflow/omniflow/MainActivity;",
            "Ldev/omniflow/omniflow/TodoBridge;",
            "Ldev/omniflow/omniflow/PortableTodoLegacySqliteCapture;",
        )
        mixed = [name for name in forbidden if name in classes]
        if mixed:
            raise BundleRejected("Core implementation leaked into Todo DEX: " + ", ".join(mixed))
        return build(dex_files[0], output, version=version,
                     min_core=13, module="todo")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("feature", "core", "android-jar", "d8", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--version", type=int, default=1)
    args = parser.parse_args()
    print(package(args.feature, args.core, args.android_jar, args.d8,
                  args.output, args.version))
