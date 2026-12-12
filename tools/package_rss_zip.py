#!/usr/bin/env python3
"""Build an unsigned Core13 RSS ZIP from the independently compiled native feature AAR.

It does not sign or install executable code. Core classes are compile-only;
the only executable code included comes from the RSS-owned native AAR.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build

RSS_DEFINITIONS = {
    "Ldev/omniflow/modules/HostedModuleEntry;",
    "Ldev/omniflow/omniflow/RssDomain;",
    "Ldev/omniflow/omniflow/RssNativeScreen;",
    "Ldev/omniflow/omniflow/RssRefresh;",
    "Ldev/omniflow/omniflow/RssStateStore;",
}
FORBIDDEN_DEFINITIONS = {
    "Ldev/omniflow/omniflow/ModuleHostActivity;",
    "Ldev/omniflow/omniflow/ModuleHostService;",
    "Ldev/omniflow/omniflow/HostedModuleScreen;",
    "Ldev/omniflow/omniflow/ZipProbeRuntime;",
    "Ldev/omniflow/omniflow/BrowserHostActivity;",
}


def package(feature: Path, core: Path, android_jar: Path, d8: Path,
            output: Path, version: int = 1) -> dict:
    for file in (feature, core, android_jar, d8):
        if not file.is_file() or file.is_symlink():
            raise ValueError("Missing or linked build input: " + file.name)
    if output.exists() or output.is_symlink():
        raise ValueError("RSS ZIP output must be new")
    with tempfile.TemporaryDirectory(prefix="omniflow-rss-dex-") as temporary:
        temp = Path(temporary)
        for label, source in (("rss", feature), ("core", core)):
            with zipfile.ZipFile(source) as archive:
                (temp / (label + ".jar")).write_bytes(archive.read("classes.jar"))
        destination = temp / "dex"
        destination.mkdir()
        compiler = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                    if d8.suffix.lower() == ".jar" else [str(d8)])
        subprocess.run([*compiler, "--min-api", "24", "--lib", str(android_jar),
                        "--classpath", str(temp / "core.jar"),
                        "--output", str(destination), str(temp / "rss.jar")],
                       check=True)
        outputs = sorted(p.name for p in destination.iterdir())
        if outputs != ["classes.dex"]:
            raise ValueError("Core 13 generic ZIP requires one classes.dex")
        classes = dex_class_definitions((destination / "classes.dex").read_bytes())
        missing = sorted(RSS_DEFINITIONS - classes)
        unexpected = sorted(FORBIDDEN_DEFINITIONS & classes)
        if missing or unexpected:
            raise ValueError("RSS ZIP class boundary violation; missing=" +
                             repr(missing) + ", forbidden=" + repr(unexpected))
        return build(destination / "classes.dex", output,
                     version=version, min_core=13, module="rss")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("feature", "core", "android-jar", "d8", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--version", type=int, default=1)
    args = parser.parse_args()
    try:
        print(package(args.feature, args.core, args.android_jar,
                      args.d8, args.output, args.version))
    except (OSError, ValueError, subprocess.CalledProcessError,
            zipfile.BadZipFile) as error:
        parser.exit(2, "RSS_ZIP_REFUSED: " + str(error) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
