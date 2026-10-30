#!/usr/bin/env python3
"""Fail-closed Core13 APK / signed AI ZIP identity and package checks.

This never executes a model API call, installs a ZIP or substitutes for ART tests.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import sys
import zipfile

from verify_zip_release_pair import (
    ReleasePairRejected, checked_command, inspect_core_apk, parse_badging,
    parse_apk_signer, parse_jar_signer, require_signed_jar_payload, sha256,
)


def inspect_ai_zip(path: Path, version: int) -> dict:
    try:
        with zipfile.ZipFile(path) as jar:
            names = jar.namelist()
            if len(names) != len(set(x.casefold() for x in names)):
                raise ReleasePairRejected("Duplicate ZIP entries")
            manifest = json.loads(jar.read("module.json"))
            if not isinstance(manifest, dict) or set(manifest) != {
                "schemaVersion", "id", "versionCode", "minCoreVersionCode",
                "interfaceVersion", "entryClass",
            }:
                raise ReleasePairRejected("Unknown AI ZIP manifest fields")
            if set(names) - {"module.json", "classes.dex", "META-INF/MANIFEST.MF",
                              "META-INF/"} - {
                x for x in names if x.startswith("META-INF/") and
                x.endswith((".SF", ".RSA", ".EC"))
            }:
                raise ReleasePairRejected("AI ZIP includes unexpected resources/code")
            if not any(x.endswith(".SF") for x in names) or not any(
                x.endswith((".RSA", ".EC")) for x in names
            ):
                raise ReleasePairRejected("Unsigned AI ZIP")
    except (OSError, KeyError, json.JSONDecodeError, zipfile.BadZipFile) as error:
        raise ReleasePairRejected("Unreadable AI ZIP") from error
    if (manifest["schemaVersion"] != 1 or manifest["id"] != "ai" or
        manifest["entryClass"] != "dev.omniflow.modules.HostedModuleEntry" or
        manifest["interfaceVersion"] != 1 or
        type(manifest["versionCode"]) is not int or manifest["versionCode"] < 1 or
        type(manifest["minCoreVersionCode"]) is not int or
        manifest["minCoreVersionCode"] != 13 or version != 13):
        raise ReleasePairRejected("AI ZIP is incompatible with Core13")
    return {"moduleId": "ai", "moduleVersion": manifest["versionCode"],
            "minCoreVersionCode": 13}


def verify(apk: Path, module_zip: Path, aapt: Path,
           apksigner: Path, purpose: str = "local-test") -> dict:
    core = inspect_core_apk(apk)
    version = parse_badging(checked_command(str(aapt), "dump", "badging", str(apk)))
    module = inspect_ai_zip(module_zip, version)
    apk_signer = parse_apk_signer(
        checked_command(str(apksigner), "verify", "--print-certs", str(apk))
    )
    jar_output = checked_command("jarsigner", "-J-Duser.language=en",
                                 "-verify", str(module_zip))
    require_signed_jar_payload(jar_output)
    jar_signer = parse_jar_signer(
        checked_command("keytool", "-J-Duser.language=en", "-printcert",
                        "-jarfile", str(module_zip))
    )
    if jar_signer != apk_signer:
        raise ReleasePairRejected("Core13 APK / AI ZIP signing identities differ")
    return {
        **core, **module,
        "coreVersionCode": version, "coreSha256": sha256(apk),
        "aiZipSha256": sha256(module_zip), "certificateSha256": apk_signer,
        "signingPurpose": purpose, "deviceTested": False,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "module-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--signing-purpose", choices=("local-test", "production"),
                        default="local-test")
    args = parser.parse_args()
    try:
        result = verify(args.apk, args.module_zip, args.aapt,
                        args.apksigner, args.signing_purpose)
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                               encoding="utf-8")
        print("AI_CORE13_PAIR_VERIFIED (on-device execution NOT RUN)")
        return 0
    except (ReleasePairRejected, OSError) as error:
        print("AI_CORE13_PAIR_REFUSED: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
