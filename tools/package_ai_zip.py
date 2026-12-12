#!/usr/bin/env python3
"""Package AI's real Android feature AAR as a Core13 fixed-entry unsigned ZIP.

Only the AI feature's DEX is included; Core ABI, Flutter AOT, APK manifests and
Android component classes stay in the installed Core APK. Signing is external.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build

ENTRY = "Ldev/omniflow/modules/HostedModuleEntry;"
AI_CLASSES = {
    ENTRY,
    "Ldev/omniflow/omniflow/AiZipScreen;",
    "Ldev/omniflow/omniflow/AiZipTransport;",
    "Ldev/omniflow/omniflow/AiZipHistory;",
    "Ldev/omniflow/omniflow/RouterAiDraftPortAdapter;",
}
FORBIDDEN = {
    "Ldev/omniflow/omniflow/HostedModuleScreen;",
    "Ldev/omniflow/omniflow/ModuleHostActivity;",
    "Ldev/omniflow/omniflow/ZipProbeRuntime;",
    "Ldev/omniflow/omniflow/RouterEntryActivity;",
}


def package(feature: Path, core: Path, android_jar: Path, d8: Path,
            output: Path, version: int) -> dict:
    if not feature.is_file() or not core.is_file() or not android_jar.is_file():
        raise ValueError("Feature AAR, Core AAR and Android platform jar are required")
    with tempfile.TemporaryDirectory(prefix="omniflow-ai-zip-") as temp:
        folder = Path(temp)
        for name, source in [("feature", feature), ("core", core)]:
            with zipfile.ZipFile(source) as aar:
                (folder / (name + ".jar")).write_bytes(aar.read("classes.jar"))
        dex_dir = folder / "dex"
        dex_dir.mkdir()
        compiler = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                    if d8.suffix.lower() == ".jar" else [str(d8)])
        subprocess.run(
            [*compiler, "--min-api", "24", "--lib", str(android_jar),
             "--classpath", str(folder / "core.jar"), "--output", str(dex_dir),
             str(folder / "feature.jar")], check=True,
        )
        entries = sorted(dex_dir.iterdir())
        if [item.name for item in entries] != ["classes.dex"]:
            raise ValueError("AI ZIP v1 requires exactly one bounded DEX")
        classes = dex_class_definitions(entries[0].read_bytes())
        if not AI_CLASSES.issubset(classes):
            raise ValueError("Missing native AI ZIP class definitions: " +
                             ", ".join(sorted(AI_CLASSES - classes)))
        if classes & FORBIDDEN:
            raise ValueError("Core ABI implementation was bundled into AI")
        if any(name.startswith("Lio/flutter/") for name in classes):
            raise ValueError("Flutter embedding must remain in Core")
        return build(entries[0], output, version=version, min_core=13, module="ai")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("feature", "core", "android-jar", "d8", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--version", type=int, default=1)
    args = parser.parse_args()
    print(package(args.feature, args.core, args.android_jar, args.d8,
                  args.output, args.version))


if __name__ == "__main__":
    main()
