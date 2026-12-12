#!/usr/bin/env python3
"""Verify an ARM64 Core 13+ release APK and a signed Home ZIP as a matched pair.

Checks archive contract, SHA, Android signer equality, minimum Core version and
declared system component names. Does NOT exercise Android's HOME role,
AppComponentFactory instantiation, AppWidgetHost or user-visible fallback.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import sys
import zipfile

from verify_zip_release_pair import (
    ReleasePairRejected, checked_command, inspect_core_apk, parse_badging,
    parse_apk_signer, parse_jar_signer, require_signed_jar_payload, sha256,
)

REQUIRED_ENTRY = "dev.omniflow.omniflow.HomeZipEntry"
REQUIRED_HOME = "dev.omniflow.omniflow.OmniHomeActivity"
REQUIRED_FACTORY = "dev.omniflow.omniflow.OmniHostComponentFactory"


def inspect_home_zip(path: Path) -> dict:
    if not path.is_file() or path.is_symlink():
        raise ReleasePairRejected("Missing or unsafe Home ZIP")
    try:
        with zipfile.ZipFile(path) as jar:
            members = jar.infolist()
            names = [entry.filename for entry in members]
            if len(members) > 128 or len(set(name.lower() for name in names)) != len(names):
                raise ReleasePairRejected("Unsafe or duplicate Home ZIP entries")
            if not {"module.json", "classes.dex", "META-INF/MANIFEST.MF"}.issubset(names):
                raise ReleasePairRejected("Home ZIP is missing required payload")
            if not any(name.startswith("META-INF/") and name.endswith(".SF") for name in names):
                raise ReleasePairRejected("Home ZIP is unsigned")
            if not any(name.startswith("META-INF/") and name.endswith((".RSA", ".EC")) for name in names):
                raise ReleasePairRejected("Home ZIP signer certificate missing")
            manifest_bytes = jar.read("module.json")
            if len(manifest_bytes) > 4096:
                raise ReleasePairRejected("Home module manifest too large")
            manifest = json.loads(manifest_bytes.decode("utf-8"))
            magic = jar.read("classes.dex")[:8]
            if not re.fullmatch(rb"dex\n0[0-9]{2}\x00", magic):
                raise ReleasePairRejected("Home ZIP contains no Android DEX")
    except (OSError, UnicodeError, zipfile.BadZipFile, json.JSONDecodeError) as exc:
        raise ReleasePairRejected("Invalid Home ZIP archive") from exc
    if not isinstance(manifest, dict) or set(manifest) != {
        "schemaVersion", "id", "versionCode", "minCoreVersionCode",
        "interfaceVersion", "entryClass",
    }:
        raise ReleasePairRejected("Unexpected Home ZIP manifest")
    if (
        manifest["schemaVersion"] != 1 or manifest["id"] != "home" or
        manifest["entryClass"] != REQUIRED_ENTRY or manifest["interfaceVersion"] != 1 or
        type(manifest["versionCode"]) is not int or manifest["versionCode"] <= 0 or
        type(manifest["minCoreVersionCode"]) is not int or
        manifest["minCoreVersionCode"] != 13
    ):
        raise ReleasePairRejected("Home ZIP must target the exact Core13 ABI")
    return {
        "moduleId": "home", "moduleVersion": manifest["versionCode"],
        "minCoreVersionCode": 13, "fixedEntryClass": REQUIRED_ENTRY,
    }


def verify(apk: Path, module_zip: Path, *, aapt: Path, apksigner: Path) -> dict:
    core = inspect_core_apk(apk)
    badging = checked_command(str(aapt), "dump", "badging", str(apk))
    version = parse_badging(badging)
    if version < 13:
        raise ReleasePairRejected("Home ZIP requires Core versionCode >= 13; the build also pins its SHA and checks DEX ABI")
    home = inspect_home_zip(module_zip)

    tree = checked_command(str(aapt), "dump", "xmltree", str(apk), "AndroidManifest.xml")
    if not any(name in tree for name in (REQUIRED_HOME, ".OmniHomeActivity")):
        raise ReleasePairRejected("Core APK does not declare its fixed HOME Activity")
    if not any(name in tree for name in (REQUIRED_FACTORY, ".OmniHostComponentFactory")):
        raise ReleasePairRejected("Core APK does not declare its fixed AppComponentFactory")
    if "android.intent.category.HOME" not in tree:
        raise ReleasePairRejected("Core APK lacks a HOME intent-filter")
    if "android.intent.category.DEFAULT" not in tree:
        raise ReleasePairRejected("Core APK lacks a HOME default category")
    # Source and Android runtime must still confirm that the exact HOME Activity
    # is initially disabled and not selected until the full ZIP host gate passes.

    apk_cert = parse_apk_signer(checked_command(
        str(apksigner), "verify", "--print-certs", str(apk)))
    jar_verification = checked_command("jarsigner", "-J-Duser.language=en", "-verify", "-verbose", str(module_zip))
    require_signed_jar_payload(jar_verification)
    jar_cert = parse_jar_signer(checked_command(
        "keytool", "-J-Duser.language=en", "-printcert", "-jarfile", str(module_zip)))
    if apk_cert != jar_cert:
        raise ReleasePairRejected("Core13 APK / Home ZIP signing certificate mismatch")
    return {
        **core, **home,
        "coreVersionCode": version, "coreSha256": sha256(apk),
        "homeSha256": sha256(module_zip), "coreBytes": apk.stat().st_size,
        "homeBytes": module_zip.stat().st_size, "certificateSha256": apk_cert,
        "buildMode": "release", "deviceTested": False, "homeRoleTested": False,
        "widgetBoundOnDevice": False, "fallbackTested": False,
        "hostReadyAtRuntime": "unverified",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "module-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        result = verify(args.apk, args.module_zip, aapt=args.aapt, apksigner=args.apksigner)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n",
                               encoding="utf-8")
        print("HOME_ZIP_RELEASE_PAIR_VERIFIED; Android launcher device tests NOT RUN")
        return 0
    except (OSError, ValueError, ReleasePairRejected) as exc:
        print("HOME_ZIP_RELEASE_PAIR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
