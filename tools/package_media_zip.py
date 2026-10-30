#!/usr/bin/env python3
"""Build an unsigned Media DEX ZIP candidate from isolated Release AARs.

No Media3/Guava bytecode is copied to Core. Core 13 accepts one classes.dex
and a strict asset allowlist: reject multidex, absent runtime dependencies or
Core-owned types rather than silently expanding those immutable limits.

The result is a CODE candidate. Media3 AAR Android resources are not usable
merely because their classes are in this ZIP; hostReady and device tests are
separate mandatory gates. Sign only with the installed Core APK certificate.
"""
from __future__ import annotations

import argparse
from io import BytesIO
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build as build_zip

NS = "dev/omniflow/omniflow/"
OWNED = (
    "MediaZipEntry", "MediaCapabilityPortAdapter", "MediaPlayerActivity",
    "MediaDownloadsActivity", "MediaShareActivity", "MediaPlaybackService",
    "MediaDownloadService", "PlayerPipActionReceiver",
)
CORE_ONLY = (
    "ZipMediaEntrypoint", "ZipProbeRuntime", "MediaCapabilityProtocolV1",
    "ModuleHostContractV1", "OmniHostComponentFactory", "MainActivity",
    "BrowserHostActivity",
)
REQUIRED_RUNTIME = {
    "androidx/media3/exoplayer/ExoPlayer.class",
    "androidx/media3/exoplayer/offline/DownloadService.class",
    "androidx/media3/exoplayer/hls/HlsMediaSource.class",
    "androidx/media3/exoplayer/dash/DashMediaSource.class",
    "androidx/media3/exoplayer/scheduler/PlatformScheduler$PlatformSchedulerService.class",
    "androidx/media3/session/MediaSessionService.class",
    "androidx/media3/ui/PlayerView.class",
    "androidx/media3/database/StandaloneDatabaseProvider.class",
    "androidx/media3/datasource/cache/SimpleCache.class",
    "androidx/media3/datasource/DefaultHttpDataSource.class",
    "com/google/common/util/concurrent/ListenableFuture.class",
    "com/google/common/util/concurrent/SettableFuture.class",
}
MAX_JARS = 48
MAX_DEPENDENCY_BYTES = 96 * 1024 * 1024
SUFFIX_RESOURCE = "okhttp3/internal/publicsuffix/publicsuffixes.gz"


class MediaZipRejected(ValueError):
    pass


def jar_classes(data: bytes) -> set[str]:
    try:
        with zipfile.ZipFile(BytesIO(data)) as jar:
            return {entry for entry in jar.namelist() if entry.endswith(".class")
                    and not entry.startswith("META-INF/")}
    except zipfile.BadZipFile as exc:
        raise MediaZipRejected("Invalid dependency classes.jar") from exc


def aar_classes(path: Path) -> tuple[bytes, set[str]]:
    try:
        with zipfile.ZipFile(path) as archive:
            content = archive.read("classes.jar")
        return content, jar_classes(content)
    except (OSError, KeyError, zipfile.BadZipFile) as exc:
        raise MediaZipRejected("Release AAR classes.jar missing or corrupt") from exc


def dependency_inventory(folder: Path, core: set[str], feature: set[str]) -> tuple[list[Path], dict]:
    if not folder.is_dir() or folder.is_symlink():
        raise MediaZipRejected("Resolved Release runtime dependencies directory missing")
    jars = sorted(folder.glob("*.jar"))
    if not jars or len(jars) > MAX_JARS or any(not p.is_file() or p.is_symlink() for p in jars):
        raise MediaZipRejected("Invalid number/type of runtime dependency JARs")
    if sum(p.stat().st_size for p in jars) > MAX_DEPENDENCY_BYTES:
        raise MediaZipRejected("Runtime dependency size requires M00 review")
    seen: set[str] = set(core) | set(feature)
    runtime: set[str] = set()
    public_suffix: bytes | None = None
    for path in jars:
        try:
            with zipfile.ZipFile(path) as jar:
                classes = {name for name in jar.namelist() if name.endswith(".class")
                           and not name.startswith("META-INF/")}
                duplicated = classes & seen
                if duplicated:
                    raise MediaZipRejected("Duplicate or Core-owned runtime class: " +
                                           sorted(duplicated)[0])
                seen.update(classes)
                runtime.update(classes)
                if SUFFIX_RESOURCE in jar.namelist():
                    if public_suffix is not None:
                        raise MediaZipRejected("Ambiguous OkHttp public suffix resource")
                    public_suffix = jar.read(SUFFIX_RESOURCE)
        except zipfile.BadZipFile as exc:
            raise MediaZipRejected("Invalid runtime dependency JAR") from exc
    missing = REQUIRED_RUNTIME - runtime
    if missing:
        raise MediaZipRejected("Media3/Guava runtime closure missing: " + ", ".join(sorted(missing)))
    # The only non-DEX resource permitted by Core 13 here is OkHttp's public
    # suffix database. Media3 Android res/ needs a separate host resource fix.
    assets = {SUFFIX_RESOURCE: public_suffix} if public_suffix is not None else {}
    if public_suffix is not None and len(public_suffix) > 65536:
        raise MediaZipRejected("Oversized OkHttp public suffix database")
    return jars, assets


def package(feature: Path, core: Path, dependencies: Path, android_jar: Path,
            d8: Path, output: Path, version: int) -> dict:
    if version < 1 or not android_jar.is_file() or not d8.is_file():
        raise MediaZipRejected("Invalid Media version, Android SDK or D8 compiler")
    if output.exists() or output.is_symlink():
        raise MediaZipRejected("Output already exists")
    media_bytes, media_classes = aar_classes(feature)
    core_bytes, core_classes = aar_classes(core)
    if not all(NS + name + ".class" in media_classes for name in OWNED):
        raise MediaZipRejected("Media AAR missing required player/download/receiver class")
    if not all(NS + name + ".class" in core_classes for name in CORE_ONLY[:4]):
        raise MediaZipRejected("Core 13 ABI is missing from the isolated Core AAR")
    if (media_classes & core_classes or
        any(NS + name + ".class" in media_classes for name in CORE_ONLY) or
        any(NS + name + ".class" in core_classes for name in OWNED)):
        raise MediaZipRejected("Media/Core AAR class ownership violated")
    jars, assets = dependency_inventory(dependencies, core_classes, media_classes)
    with tempfile.TemporaryDirectory(prefix="omniflow-media-dex-") as folder:
        temp = Path(folder)
        feature_jar, core_jar = temp / "feature.jar", temp / "core.jar"
        feature_jar.write_bytes(media_bytes)
        core_jar.write_bytes(core_bytes)
        dex_folder = temp / "dex"
        dex_folder.mkdir()
        compiler = (["java", "-cp", str(d8), "com.android.tools.r8.D8"]
                    if d8.suffix.lower() == ".jar" else [str(d8)])
        subprocess.run([*compiler, "--min-api", "28", "--lib", str(android_jar),
                        "--classpath", str(core_jar), "--output", str(dex_folder),
                        str(feature_jar), *map(str, jars)], check=True)
        produced = sorted(p.name for p in dex_folder.iterdir())
        if produced != ["classes.dex"]:
            raise MediaZipRejected("Core 13 ZIP format does not support Media multidex: M00 required")
        classes = dex_class_definitions((dex_folder / "classes.dex").read_bytes())
        required = {f"L{NS}{name};" for name in OWNED} | {
            "L" + path.removesuffix(".class") + ";" for path in REQUIRED_RUNTIME
        }
        missing = required - classes
        if missing:
            raise MediaZipRejected("Media ZIP DEX missing classes: " + ", ".join(sorted(missing)))
        if any(f"L{NS}{name};" in classes for name in CORE_ONLY):
            raise MediaZipRejected("Core ABI implementation copied into Media ZIP")
        result = build_zip(dex_folder / "classes.dex", output, version=version,
                           min_core=13, module="media", resources=assets)
    return {
        **result, "mediaZipInstallable": False, "deviceTested": False,
        "dependencyJars": len(jars), "runtimeClasses": len(classes),
        "pendingGate": "Core Android Media3 resources + API28 service/ART acceptance",
    }


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("feature", "core", "dependencies", "android-jar", "d8", "output"):
        p.add_argument("--" + key, type=Path, required=True)
    p.add_argument("--version", type=int, default=1)
    args = p.parse_args()
    try:
        print(package(args.feature, args.core, args.dependencies, args.android_jar,
                      args.d8, args.output, args.version))
        return 0
    except (MediaZipRejected, ValueError, OSError, subprocess.CalledProcessError) as exc:
        print("MEDIA_ZIP_CANDIDATE_REJECTED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
