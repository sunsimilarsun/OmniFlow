#!/usr/bin/env python3
"""Create an UNSIGNED Z1 ZIP/JAR container for a developer-owned DEX probe.

This script NEVER signs or installs code. Use jarsigner with the SAME private
key/certificate as the installed OmniFlow Core; keys are not stored in git.
Android verifies the complete signed JAR before loading its classes.dex.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
from pathlib import Path
import sys
import zipfile

PROBE_ID = "z1_probe"
ENTRY_CLASS = "dev.omniflow.z1.ProbeEntry"
GENERIC_MODULES = {"rss", "notes", "todo", "ai", "actions"}
SYSTEM_MODULES = {"media", "home"}
MODULE_IDS = {PROBE_ID, "browser"} | GENERIC_MODULES | SYSTEM_MODULES
ENTRY_CLASSES = {
    PROBE_ID: ENTRY_CLASS,
    "browser": "dev.omniflow.omniflow.BrowserZipEntry",
    "media": "dev.omniflow.omniflow.MediaZipEntry",
    "home": "dev.omniflow.omniflow.HomeZipEntry",
    **{id: "dev.omniflow.modules.HostedModuleEntry" for id in GENERIC_MODULES},
}
MAX_DEX_BYTES = 12 * 1024 * 1024
MAX_GENERIC_DEX_BYTES = 24 * 1024 * 1024


class BundleRejected(ValueError):
    pass


def build(dex: Path, output: Path, *, version: int, min_core: int, module: str = PROBE_ID, resources: dict | None = None) -> dict:
    if module not in MODULE_IDS:
        raise BundleRejected("Unsupported ZIP module")
    resources = resources or {}
    for name, data in resources.items():
        if name == "okhttp3/internal/publicsuffix/publicsuffixes.gz":
            if module not in ("browser", "media", "rss", "ai") or len(data) > 65536:
                raise BundleRejected("Unexpected HTTP resource")
        elif module == PROBE_ID or not name.startswith("assets/") or len(name) > 180 or (
            len(data) > 4 * 1024 * 1024 or not all(
                len(segment) in range(1, 65) and segment not in (".", "..") and
                re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*", segment)
                for segment in name.removeprefix("assets/").split("/")
            ) or len(name.removeprefix("assets/").split("/")) > 4 or
            name.rsplit(".", 1)[-1] not in {
                "json", "txt", "md", "html", "css", "png", "jpg",
                "jpeg", "webp", "svg", "xml", "gz", "ttf", "otf", "woff2"
            }
        ):
            raise BundleRejected("Unsafe or oversized module asset")
    if module == "browser" and min_core < 10:
        raise BundleRejected("Browser ABI requires Core versionCode >= 10")
    if module not in (PROBE_ID, "browser") and min_core < 12:
        raise BundleRejected("Universal host/provider ABI requires Core versionCode >= 12")
    if version <= 0 or min_core <= 0:
        raise BundleRejected("Module and Core versions must be positive integers")
    if not dex.is_file() or dex.is_symlink() or output.exists() or output.is_symlink():
        raise BundleRejected("Dex must exist and output must be new")
    if dex.resolve() == output.resolve():
        raise BundleRejected("Input and output paths must differ")
    size = dex.stat().st_size
    if size < 16 or size > (MAX_DEX_BYTES if module in (PROBE_ID, "browser") else MAX_GENERIC_DEX_BYTES):
        raise BundleRejected("Dex size outside Z1 bounds")
    with dex.open("rb") as stream:
        header = stream.read(8)
    if not (header[:5] == bytes((100, 101, 120, 10, 48)) and header[7] == 0):
        raise BundleRejected("Expected an Android DEX, not a JVM class or APK")
    manifest = {
        "schemaVersion": 1,
        "id": module,
        "versionCode": version,
        "minCoreVersionCode": min_core,
        "interfaceVersion": 1,
        "entryClass": ENTRY_CLASSES[module],
    }
    content = (json.dumps(manifest, ensure_ascii=True, sort_keys=True,
                          separators=(",", ":")) + chr(10)).encode("utf-8")
    if len(content) > 4096:
        raise BundleRejected("Manifest too large")
    output.parent.mkdir(parents=True, exist_ok=True)
    try:
        with zipfile.ZipFile(output, "x", compression=zipfile.ZIP_DEFLATED,
                             compresslevel=9) as jar:
            for name, value in [("module.json", content), ("classes.dex", dex.read_bytes()), *resources.items()]:
                entry = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                entry.compress_type = zipfile.ZIP_DEFLATED
                entry.external_attr = 0o100444 << 16
                jar.writestr(entry, value, compress_type=zipfile.ZIP_DEFLATED,
                             compresslevel=9)
        if output.stat().st_size > (16 if module in (PROBE_ID, "browser") else 32) * 1024 * 1024:
            raise BundleRejected("Archive exceeds module size limit")
    except Exception:
        output.unlink(missing_ok=True)
        raise
    return {"file": str(output), "unsigned": True, "module": module,
            "versionCode": version, "minCoreVersionCode": min_core,
            "sha256": hashlib.sha256(output.read_bytes()).hexdigest()}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dex", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version-code", type=int, required=True)
    parser.add_argument("--min-core-version-code", type=int, required=True)
    parser.add_argument("--module", choices=sorted(MODULE_IDS), default=PROBE_ID)
    args = parser.parse_args()
    try:
        print(json.dumps(build(args.dex, args.output,
            version=args.version_code, min_core=args.min_core_version_code, module=args.module),
            ensure_ascii=False, indent=2))
        print("UNSIGNED: sign the ZIP/JAR using jarsigner and Core's signing key",
              file=sys.stderr)
        return 0
    except (BundleRejected, OSError, ValueError) as error:
        print("Z1_BUNDLE_REFUSED: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
