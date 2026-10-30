#!/usr/bin/env python3
"""Build an unsigned Media DEX ZIP from isolated AARs and the actual Core APK.

Media v2 binds every private AndroidX R class to Core 15's resource table.
Implementation bytecode stays in the ZIP; its complete resolved closure is
checked against the same pinned inputs that produced Core's resource AARs.
Reject multidex, missing dependencies and Core-owned types. Sign only with
the installed Core certificate; hostReady and device acceptance remain gates.
"""
from __future__ import annotations

import argparse
import json
from io import BytesIO
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

from verify_module_artifact import dex_class_definitions
from zip_probe_bundle import build as build_zip
from media_resource_bridge import verify_binding, verify_runtime_inputs, CONTRACT_CLASS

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
    # Android resources live in Core. Keep only OkHttp's private Java resource;
    # the signed host-resource mapping is added by the v2 packaging path.
    assets = {SUFFIX_RESOURCE: public_suffix} if public_suffix is not None else {}
    if public_suffix is not None and len(public_suffix) > 65536:
        raise MediaZipRejected("Oversized OkHttp public suffix database")
    return jars, assets


def package(feature: Path, core: Path, dependencies: Path, android_jar: Path,
            d8: Path, output: Path, version: int, *, core_apk: Path | None = None,
            resource_jar: Path | None = None, resource_contract: Path | None = None,
            shared_libraries: list[Path] | None = None, optional_proof: Path | None = None,
            shrink_evidence: Path | None = None, annotation_libraries: list[Path] | None = None) -> dict:
    if version < 1 or not android_jar.is_file() or not d8.is_file():
        raise MediaZipRejected("Invalid Media version, Android SDK or D8 compiler")
    if output.exists() or output.is_symlink():
        raise MediaZipRejected("Output already exists")
    bound = any(p is not None for p in (core_apk, resource_jar, resource_contract))
    if version >= 2 and not bound:
        raise MediaZipRejected("Media v2 requires APK-bound resource bridge")
    if bound and (version < 2 or not all(p is not None for p in (core_apk, resource_jar, resource_contract))):
        raise MediaZipRejected("Incomplete resource bridge or invalid Media version")
    resource_info = verify_binding(resource_contract, resource_jar, core_apk) if bound else None
    if bound:
        verify_runtime_inputs(resource_info, dependencies)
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
    shrinking = None
    with tempfile.TemporaryDirectory(prefix="omniflow-media-dex-") as folder:
        temp = Path(folder)
        if bound:
            # Gradle-generated R values belong to the isolated build, not Core.
            # Replace resource classes throughout the exact private closure.
            filtered = temp / "runtime"
            filtered.mkdir()
            r_prefixes = {b["package"].replace(".", "/") + "/R" for b in resource_info["bindings"]}
            for source in sorted(dependencies.glob("*.jar")):
                with zipfile.ZipFile(source) as original, zipfile.ZipFile(filtered / source.name, "w") as dest:
                    for item in original.infolist():
                        if any(item.filename == prefix + ".class" or
                               (item.filename.startswith(prefix + "$") and item.filename.endswith(".class"))
                               for prefix in r_prefixes):
                            continue
                        dest.writestr(item, original.read(item))
            import shutil
            shutil.copyfile(resource_jar, filtered / "omniflow-bound-media-r.jar")
            dependencies = filtered
        jars, assets = dependency_inventory(dependencies, core_classes, media_classes)
        if bound:
            assets["assets/media/host-resource-contract.json"] = resource_contract.read_bytes()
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
        if produced != ["classes.dex"] and bound and shared_libraries and optional_proof and shrink_evidence:
            from shrink_media_zip import shrink
            reduced = temp / "single-dex"
            shrinking = shrink(feature_jar, jars, core_jar, android_jar, d8, dex_folder, reduced,
                               shrink_evidence, shared_libraries, optional_proof, resource_info, annotation_libraries)
            dex_folder = reduced
            produced = sorted(p.name for p in dex_folder.iterdir())
        if produced != ["classes.dex"]:
            raise MediaZipRejected("Core 13 ZIP format does not support Media multidex: M00 required")
        classes = dex_class_definitions((dex_folder / "classes.dex").read_bytes())
        required = {f"L{NS}{name};" for name in OWNED} | {
            "L" + path.removesuffix(".class") + ";" for path in REQUIRED_RUNTIME
        }
        missing = required - classes
        if bound and "L" + CONTRACT_CLASS.replace(".", "/") + ";" not in classes:
            raise MediaZipRejected("Generated resource verifier absent from DEX")
        if missing:
            raise MediaZipRejected("Media ZIP DEX missing classes: " + ", ".join(sorted(missing)))
        if any(f"L{NS}{name};" in classes for name in CORE_ONLY):
            raise MediaZipRejected("Core ABI implementation copied into Media ZIP")
        result = build_zip(dex_folder / "classes.dex", output, version=version,
                           min_core=15 if bound else 13, module="media", resources=assets)
    return {
        **result, "mediaZipInstallable": False, "deviceTested": False,
        "dependencyJars": len(jars), "runtimeClasses": len(classes),
        "resourceIdMappingBound": bound,
        "reachabilityShrinking": shrinking is not None,
        "pendingGate": "API28 service/ART acceptance" if bound else "Core Android Media3 resources + API28 service/ART acceptance",
    }


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("feature", "core", "dependencies", "android-jar", "d8", "output"):
        p.add_argument("--" + key, type=Path, required=True)
    p.add_argument("--version", type=int, default=2)
    p.add_argument("--report", type=Path)
    p.add_argument("--shared-library", type=Path, action="append", default=[])
    p.add_argument("--annotation-library", type=Path, action="append", default=[])
    p.add_argument("--optional-proof", type=Path)
    p.add_argument("--shrink-evidence", type=Path)
    for key in ("core-apk", "resource-jar", "resource-contract"):
        p.add_argument("--" + key, type=Path)
    args = p.parse_args()
    try:
        result = package(args.feature, args.core, args.dependencies, args.android_jar,
                      args.d8, args.output, args.version, core_apk=args.core_apk,
                      resource_jar=args.resource_jar, resource_contract=args.resource_contract,
                      shared_libraries=args.shared_library, optional_proof=args.optional_proof,
                      shrink_evidence=args.shrink_evidence, annotation_libraries=args.annotation_library)
        if args.report:
            args.report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result))
        return 0
    except (MediaZipRejected, ValueError, OSError, subprocess.CalledProcessError) as exc:
        print("MEDIA_ZIP_CANDIDATE_REJECTED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
