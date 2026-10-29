#!/usr/bin/env python3
"""Build the UNSIGNED Home ZIP container from an actual isolated Home AAR.

D8 compiles the Home library only; Core classes stay in the host APK. This
script does not create an Activity manifest, fake a WidgetId, sign an archive or
claim device acceptance. The caller must sign using Core's signing identity.
"""
from __future__ import annotations

import argparse
import io
from pathlib import Path
import subprocess
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build

PREFIX = "Ldev/omniflow/omniflow/"
REQUIRED = {
    PREFIX + name + ";" for name in (
        "HomeZipEntry", "OmniHomeActivity", "HomeProjectionPortAdapter",
        "HomeLayoutStore", "HomeWidgetCoordinator", "HomeWidgetState",
        "HomeGesturePolicy",
    )
}
FORBIDDEN = {
    PREFIX + name + ";" for name in (
        "ZipProbeRuntime", "ZipProbePolicy", "ModuleHostActivity",
        "ModuleSystemComponentSwitch", "OmniHostComponentFactory",
        "OmniHostApplication", "HomeProjectionPort",
    )
}


class HomeBundleRejected(ValueError):
    pass


def validate_classes(definitions: set[str]) -> None:
    missing = REQUIRED - definitions
    core_leaks = FORBIDDEN & definitions
    if missing:
        raise HomeBundleRejected("Missing Home DEX classes: " + ", ".join(sorted(missing)))
    if core_leaks:
        raise HomeBundleRejected("Core ABI leaked into Home DEX: " + ", ".join(sorted(core_leaks)))
    if any(value.startswith("Landroidx/media3/") or value.startswith("Lokhttp3/") for value in definitions):
        raise HomeBundleRejected("Home DEX unexpectedly includes Media/Browser dependencies")


def aar_classes(path: Path) -> bytes:
    if not path.is_file() or path.is_symlink():
        raise HomeBundleRejected("AAR missing or not a regular file: " + str(path))
    try:
        with zipfile.ZipFile(path) as aar:
            value = aar.read("classes.jar")
        with zipfile.ZipFile(io.BytesIO(value)) as jar:
            if not jar.testzip() is None:
                raise HomeBundleRejected("Corrupted AAR classes.jar")
            if "dev/omniflow/omniflow/HomeZipEntry.class" in jar.namelist():
                pass
            elif path.name.startswith("feature-"):
                raise HomeBundleRejected("HomeZipEntry absent in Home AAR")
        return value
    except (zipfile.BadZipFile, KeyError) as exc:
        raise HomeBundleRejected("Missing or damaged AAR classes.jar") from exc


def package_home(feature: Path, core: Path, android_jar: Path, d8: Path,
                 output: Path, version: int) -> dict:
    if version <= 0:
        raise HomeBundleRejected("Module version must be positive")
    if not android_jar.is_file() or not d8.is_file():
        raise HomeBundleRejected("Android SDK 36 platform or D8 is missing")
    if output.exists() or output.is_symlink():
        raise HomeBundleRejected("Refuse to overwrite a prior Home ZIP")
    home_jar = aar_classes(feature)
    core_jar = aar_classes(core)
    with tempfile.TemporaryDirectory(prefix="omniflow-home-zip-") as tmp:
        work = Path(tmp)
        home = work / "home.jar"
        host = work / "core.jar"
        home.write_bytes(home_jar)
        host.write_bytes(core_jar)
        dex_dir = work / "dex"
        dex_dir.mkdir()
        compiler = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                    if d8.suffix.lower() == ".jar" else [str(d8)])
        subprocess.run(
            [*compiler, "--min-api", "28", "--lib", str(android_jar),
             "--classpath", str(host), "--output", str(dex_dir), str(home)],
            check=True
        )
        if {p.name for p in dex_dir.iterdir()} != {"classes.dex"}:
            raise HomeBundleRejected("Home ZIP requires one bounded Android classes.dex")
        validate_classes(dex_class_definitions((dex_dir / "classes.dex").read_bytes()))
        return build(dex_dir / "classes.dex", output, version=version,
                     min_core=13, module="home")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("feature", "core", "android-jar", "d8", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--version", type=int, default=1)
    args = parser.parse_args()
    try:
        result = package_home(args.feature, args.core, args.android_jar, args.d8,
                              args.output, args.version)
        print(result)
        print("UNSIGNED; verify matching Core signer before any installation")
        return 0
    except (HomeBundleRejected, OSError, subprocess.CalledProcessError, ValueError) as exc:
        parser.exit(2, "HOME_ZIP_BUNDLE_REFUSED: " + str(exc) + "\n")


if __name__ == "__main__":
    main()
