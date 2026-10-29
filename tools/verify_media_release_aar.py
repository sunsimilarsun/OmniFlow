#!/usr/bin/env python3
"""Check that independent Release AARs keep the Core/Media class boundary.

An AAR cannot be installed by OmniFlow's ZIP installer. This gate is required
before attempting a Media3 DEX/resource packaging and fixed Android host.
"""
from __future__ import annotations

import argparse
from io import BytesIO
import hashlib
import json
from pathlib import Path
import sys
import zipfile


class MediaAarRejected(ValueError):
    pass


MEDIA_CLASSES = (
    "MediaZipEntry",
    "MediaCapabilityPortAdapter",
    "MediaPlayerActivity",
    "MediaDownloadsActivity",
    "MediaShareActivity",
    "MediaPlaybackService",
    "MediaDownloadService",
)
CORE_CLASSES = ("ZipMediaEntrypoint", "MediaCapabilityPort")
FQCN_PATH = "dev/omniflow/omniflow/"


def read_classes(path: Path) -> set[str]:
    try:
        with zipfile.ZipFile(path) as archive:
            content = archive.read("classes.jar")
        with zipfile.ZipFile(BytesIO(content)) as jar:
            return {name for name in jar.namelist() if name.endswith(".class")}
    except (OSError, KeyError, zipfile.BadZipFile) as exc:
        raise MediaAarRejected("Missing or invalid AAR classes.jar") from exc


def verify(core: Path, media: Path) -> dict:
    core_classes = read_classes(core)
    media_classes = read_classes(media)
    if any(FQCN_PATH + name + ".class" not in core_classes for name in CORE_CLASSES):
        raise MediaAarRejected("Core ZIP ABI missing from Core AAR")
    if any(FQCN_PATH + name + ".class" not in media_classes for name in MEDIA_CLASSES):
        raise MediaAarRejected("Media ZIP entry or native Media engine class missing")
    if any(FQCN_PATH + name + ".class" in media_classes for name in
           (*CORE_CLASSES, "MainActivity", "ZipProbeRuntime", "BrowserHostActivity")):
        raise MediaAarRejected("Media AAR contains Core-owned implementation")
    if any(FQCN_PATH + name + ".class" in core_classes for name in MEDIA_CLASSES):
        raise MediaAarRejected("Core AAR contains Media-owned implementation")
    if any(name.startswith(("androidx/media3/", "okhttp3/", "okio/")) for name in core_classes):
        raise MediaAarRejected("Core AAR contains optional Media3/HTTP implementation")
    if any(name.startswith(("androidx/media3/", "okhttp3/", "okio/")) for name in media_classes):
        raise MediaAarRejected("Media dependencies were accidentally merged into the AAR")
    return {
        "coreAarSha256": hashlib.sha256(core.read_bytes()).hexdigest(),
        "mediaAarSha256": hashlib.sha256(media.read_bytes()).hexdigest(),
        "coreClassCount": len(core_classes), "mediaClassCount": len(media_classes),
        "mediaZipInstallable": False,
        "note": "Source compiler closure only; Media3 ZIP resources and Android hosts are not ready",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--core", required=True, type=Path)
    parser.add_argument("--media", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        result = verify(args.core, args.media)
        args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n",
                               encoding="utf-8")
        print("MEDIA_RELEASE_AAR_BOUNDARY_OK (Media ZIP install NOT READY)")
        return 0
    except (MediaAarRejected, OSError) as exc:
        print("MEDIA_AAR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
