#!/usr/bin/env python3
"""Verify a Core Release APK and the signed Media ZIP candidate.

Static identity, signed-JAR entry and DEX checks are mandatory, but none is
proof of resource inflation, Media3 service creation or successful Android
installation. Media v2 checks every bound scalar ID and styleable against
the actual APK table. Never set hostReady or installedModules from this report.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import sys
import zipfile

from verify_module_artifact import dex_class_definitions
from media_resource_bridge import verify_apk_mapping
from verify_zip_release_pair import (
    ReleasePairRejected, checked_command, inspect_core_apk, parse_apk_signer,
    parse_badging, parse_jar_signer, require_signed_jar_payload, sha256,
)

CORE_13_VERSION = 13
ENTRY = "dev.omniflow.omniflow.MediaZipEntry"
NS = "Ldev/omniflow/omniflow/"
REQUIRED_DEX = {
    NS + name + ";" for name in (
        "MediaZipEntry", "MediaCapabilityPortAdapter", "MediaPlayerActivity",
        "MediaDownloadsActivity", "MediaShareActivity", "MediaPlaybackService",
        "MediaDownloadService", "PlayerPipActionReceiver",
    )
} | {
    "Landroidx/media3/exoplayer/scheduler/PlatformScheduler$PlatformSchedulerService;",
    "Landroidx/media3/exoplayer/hls/HlsMediaSource;",
    "Landroidx/media3/exoplayer/dash/DashMediaSource;",
    "Landroidx/media3/datasource/cache/SimpleCache;",
    "Landroidx/media3/datasource/DefaultHttpDataSource;",
    "Landroidx/media3/database/StandaloneDatabaseProvider;",
    "Landroidx/media3/session/MediaSessionService;",
    "Landroidx/media3/ui/PlayerView;",
    "Lcom/google/common/util/concurrent/ListenableFuture;",
    "Lcom/google/common/util/concurrent/SettableFuture;",
}
FORBIDDEN = {
    NS + name + ";" for name in (
        "ZipMediaEntrypoint", "MediaCapabilityProtocolV1", "ZipProbeRuntime",
        "ModuleHostContractV1", "OmniHostComponentFactory", "MainActivity",
        "BrowserHostActivity",
    )
}
RESOURCE_NAMES = ("exo_player_view", "exo_player_control_view", "media3_notification_small_icon")
MAX_ARCHIVE = 32 * 1024 * 1024
MAX_UNCOMPRESSED = 64 * 1024 * 1024


def allowed_entry(name: str) -> bool:
    if name in ("module.json", "classes.dex", "META-INF/", "META-INF/MANIFEST.MF",
                "okhttp3/internal/publicsuffix/publicsuffixes.gz"):
        return True
    if re.fullmatch(r"META-INF/[A-Z0-9_-]{1,8}\.(?:SF|RSA|EC)", name):
        return True
    if name.startswith("assets/") and len(name) <= 180:
        parts = name[7:].split("/")
        if 1 <= len(parts) <= 4 and all(
            len(p) <= 64 and p not in (".", "..") and
            re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*", p)
            for p in parts
        ):
            return parts[-1].rsplit(".", 1)[-1] in {
                "json", "txt", "md", "html", "css", "png", "jpg",
                "jpeg", "webp", "svg", "xml", "gz", "ttf", "otf", "woff2",
            }
    return False


def inspect_media_zip(path: Path, core_version: int) -> dict:
    try:
        if path.stat().st_size > MAX_ARCHIVE:
            raise ReleasePairRejected("Media ZIP exceeds frozen Core archive limit")
        with zipfile.ZipFile(path) as archive:
            entries = archive.infolist()
            names = [x.filename for x in entries]
            if not (4 <= len(entries) <= 128) or len(names) != len({x.casefold() for x in names}):
                raise ReleasePairRejected("Media ZIP duplicate/excess entries")
            if any(not allowed_entry(x) for x in names):
                raise ReleasePairRejected("Media ZIP contains an unsupported resource or DEX")
            if any(item.file_size > (4 * 1024 * 1024 if item.filename.startswith("assets/")
                                     else MAX_ARCHIVE) for item in entries):
                raise ReleasePairRejected("Media ZIP resource exceeds Core limit")
            if sum(item.file_size for item in entries) > MAX_UNCOMPRESSED:
                raise ReleasePairRejected("Media ZIP uncompressed bound exceeded")
            required = {"module.json", "classes.dex", "META-INF/MANIFEST.MF"}
            if not required.issubset(names) or not any(x.endswith(".SF") for x in names) or not any(
                x.endswith((".RSA", ".EC")) for x in names
            ):
                raise ReleasePairRejected("Missing signed Media ZIP runtime entries")
            manifest = json.loads(archive.read("module.json"))
            dex = archive.read("classes.dex")
    except (OSError, zipfile.BadZipFile, UnicodeError, json.JSONDecodeError) as exc:
        raise ReleasePairRejected("Invalid signed Media ZIP") from exc
    fields = {"schemaVersion", "id", "versionCode", "minCoreVersionCode",
              "interfaceVersion", "entryClass"}
    if not isinstance(manifest, dict) or set(manifest) != fields:
        raise ReleasePairRejected("Unexpected Media ZIP manifest")
    if (type(manifest["schemaVersion"]) is not int or manifest["schemaVersion"] != 1 or
        manifest["id"] != "media" or manifest["entryClass"] != ENTRY or
        type(manifest["interfaceVersion"]) is not int or manifest["interfaceVersion"] != 1 or
        type(manifest["versionCode"]) is not int or manifest["versionCode"] < 1 or
        type(manifest["minCoreVersionCode"]) is not int or
        not 13 <= manifest["minCoreVersionCode"] <= core_version):
        raise ReleasePairRejected("Media ZIP Core 13 interface/version mismatch")
    definitions = dex_class_definitions(dex)
    if REQUIRED_DEX - definitions:
        raise ReleasePairRejected("Media ZIP DEX lacks player/service/private dependency")
    if FORBIDDEN & definitions:
        raise ReleasePairRejected("Media ZIP DEX includes Core implementation")
    if manifest["versionCode"] >= 2:
        if manifest["minCoreVersionCode"] < 15 or \
                "Ldev/omniflow/omniflow/MediaResourceContract;" not in definitions or \
                "assets/media/host-resource-contract.json" not in names:
            raise ReleasePairRejected("Media v2 requires Core15 resource binding and runtime verifier")
    return {
        "moduleId": "media", "moduleVersion": manifest["versionCode"],
        "minCoreVersionCode": manifest["minCoreVersionCode"],
        "dexBytes": len(dex), "dexClasses": len(definitions),
    }


def verify(apk: Path, module_zip: Path, *, aapt: Path, apksigner: Path,
           signing_purpose: str, aapt2: Path | None = None) -> dict:
    core = inspect_core_apk(apk)
    version = parse_badging(checked_command(str(aapt), "dump", "badging", str(apk)))
    if version < CORE_13_VERSION:
        raise ReleasePairRejected("Media ZIP requires Core 13 or newer; DEX ABI verification remains mandatory")
    media = inspect_media_zip(module_zip, version)
    apk_cert = parse_apk_signer(
        checked_command(str(apksigner), "verify", "--print-certs", str(apk)))
    signed = checked_command("jarsigner", "-J-Duser.language=en", "-verify", str(module_zip))
    require_signed_jar_payload(signed)
    jar_cert = parse_jar_signer(
        checked_command("keytool", "-J-Duser.language=en",
                        "-printcert", "-jarfile", str(module_zip)))
    if apk_cert != jar_cert:
        raise ReleasePairRejected("Media ZIP and installed Core certificates do not match")
    resources = checked_command(str(aapt), "dump", "resources", str(apk))
    resource_hits = {name: bool(re.search(r"\b" + re.escape(name) + r"\b", resources))
                     for name in RESOURCE_NAMES}
    mapping = {"resourceIdMappingVerified": False}
    if media["moduleVersion"] >= 2:
        if aapt2 is None:
            raise ReleasePairRejected("Media v2 requires aapt2 resource mapping verification")
        with zipfile.ZipFile(module_zip) as archive:
            contract = json.loads(archive.read("assets/media/host-resource-contract.json"))
            definitions = dex_class_definitions(archive.read("classes.dex"))
        owners = {row["owner"] for b in contract["bindings"] for row in b["scalars"]}
        owners |= {b["package"] + ".R$styleable" for b in contract["bindings"] if b["arrays"]}
        if any("L" + owner.replace(".", "/") + ";" not in definitions for owner in owners):
            raise ReleasePairRejected("Bound resource classes missing from signed DEX")
        mapping = verify_apk_mapping(contract, apk, aapt2)
    return {
        "schemaVersion": 1, "coreVersionCode": version,
        "coreSha256": sha256(apk), "coreBytes": apk.stat().st_size,
        "mediaSha256": sha256(module_zip), "mediaBytes": module_zip.stat().st_size,
        "certificateSha256": apk_cert, "abi": core["abi"], **media,
        "coreResourceNamesPresent": resource_hits,
        "runtimeResourceIdMappingVerified": False,
        **mapping,
        "binaryCompatVerified": False,
        "androidArtTested": False, "mediaZipInstallable": False,
        "signingPurpose": signing_purpose,
        "note": "Static signed pair only; run separate DEX ABI check and Android hostReady/ART tests",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("apk", "module-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--signing-purpose",
                        choices=("local-test", "production"), required=True)
    parser.add_argument("--aapt2", type=Path)
    args = parser.parse_args()
    try:
        result = verify(args.apk, args.module_zip,
                        aapt=args.aapt, apksigner=args.apksigner,
                        signing_purpose=args.signing_purpose, aapt2=args.aapt2)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n",
                               encoding="utf-8")
        print("MEDIA_SIGNED_PAIR_STATIC_VERIFIED (ART/device NOT RUN)")
        return 0
    except (ReleasePairRejected, OSError, ValueError) as exc:
        print("MEDIA_SIGNED_PAIR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
