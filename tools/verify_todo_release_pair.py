#!/usr/bin/env python3
"""Verify a locally built Core-13 ARM64 Release APK and signed Todo ZIP pair.

This checks artifact identity, module manifest, signatures, single-DEX allowlist
and certificate equality, but NOT Android alarm delivery or ART class loading.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import sys
import zipfile

from verify_zip_release_pair import (
    ReleasePairRejected, checked_command, inspect_core_apk,
    parse_apk_signer, parse_badging, parse_jar_signer,
    require_signed_jar_payload, sha256,
)
from verify_module_artifact import dex_class_definitions


def inspect_todo_zip(path: Path, core_version: int) -> dict:
    try:
        if path.stat().st_size > 32 * 1024 * 1024:
            raise ReleasePairRejected("Todo ZIP exceeds host archive limit")
        with zipfile.ZipFile(path) as jar:
            names = jar.namelist()
            if len(names) != len({name.casefold() for name in names}):
                raise ReleasePairRejected("Duplicate Todo ZIP entry")
            if "module.json" not in names or "classes.dex" not in names:
                raise ReleasePairRejected("Todo ZIP missing module manifest or DEX")
            if sum(n.endswith(".SF") and n.startswith("META-INF/") for n in names) != 1 or \
               sum(n.endswith((".RSA", ".EC")) and n.startswith("META-INF/")
                   for n in names) != 1:
                raise ReleasePairRejected("Todo ZIP must have exactly one signer")
            if any(not (
                name in {"module.json", "classes.dex", "META-INF/MANIFEST.MF", "META-INF/"} or
                re.fullmatch(r"META-INF/[A-Z0-9_-]{1,8}\.(SF|RSA|EC)", name)
            ) for name in names):
                raise ReleasePairRejected("Unexpected Todo executable/resource entry")
            manifest = json.loads(jar.read("module.json"))
            classes = dex_class_definitions(jar.read("classes.dex"))
    except (OSError, zipfile.BadZipFile, UnicodeError, json.JSONDecodeError, KeyError) as exc:
        raise ReleasePairRejected("Invalid Todo ZIP") from exc
    if not isinstance(manifest, dict) or set(manifest) != {
        "schemaVersion", "id", "versionCode", "minCoreVersionCode",
        "interfaceVersion", "entryClass",
    }:
        raise ReleasePairRejected("Unexpected Todo manifest fields")
    if (type(manifest["schemaVersion"]) is not int or manifest["schemaVersion"] != 1 or
        manifest["id"] != "todo" or manifest["entryClass"] != "dev.omniflow.modules.HostedModuleEntry" or
        manifest["interfaceVersion"] != 1 or
        type(manifest["versionCode"]) is not int or manifest["versionCode"] < 1 or
        type(manifest["minCoreVersionCode"]) is not int or
        manifest["minCoreVersionCode"] != 13 or core_version < 13):
        raise ReleasePairRejected("Todo requires exact ZIP ABI v1 and Core versionCode >= 13")
    required = {
        "Ldev/omniflow/modules/HostedModuleEntry;",
        "Ldev/omniflow/omniflow/TodoAlarmReceiver;",
        "Ldev/omniflow/omniflow/TodoStore;",
    }
    if not required.issubset(classes):
        raise ReleasePairRejected("Todo ZIP missing entry/receiver/store implementation")
    if "Ldev/omniflow/omniflow/ModuleHostService;" in classes:
        raise ReleasePairRejected("ModuleHostService must not be bundled as AlarmReceiver")
    return {"moduleId": "todo", "moduleVersion": manifest["versionCode"],
            "minCoreVersionCode": manifest["minCoreVersionCode"],
            "classCount": len(classes)}


def verify(apk: Path, module_zip: Path, aapt: Path, apksigner: Path, signing_purpose: str = "production") -> dict:
    core = inspect_core_apk(apk)
    version = parse_badging(checked_command(str(aapt), "dump", "badging", str(apk)))
    module = inspect_todo_zip(module_zip, version)
    apk_cert = parse_apk_signer(
        checked_command(str(apksigner), "verify", "--print-certs", str(apk)))
    require_signed_jar_payload(
        checked_command("jarsigner", "-J-Duser.language=en", "-verify", str(module_zip)))
    jar_cert = parse_jar_signer(checked_command(
        "keytool", "-J-Duser.language=en", "-printcert", "-jarfile", str(module_zip)))
    if apk_cert != jar_cert:
        raise ReleasePairRejected("Todo ZIP signer does not match the Core APK signer")
    return {"coreVersionCode": version, "coreSha256": sha256(apk),
            "todoSha256": sha256(module_zip), "certificateSha256": apk_cert,
            "signingPurpose": signing_purpose, "buildMode": "release",
            "deviceTested": False, **core, **module}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "module-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--signing-purpose", choices=("production", "local-test"), default="production")
    args = parser.parse_args()
    try:
        result = verify(args.apk, args.module_zip, args.aapt, args.apksigner, args.signing_purpose)
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                               encoding="utf-8")
        print("TODO_RELEASE_PAIR_VERIFIED (device test NOT RUN)")
        return 0
    except (ReleasePairRejected, OSError, ValueError) as exc:
        print("TODO_RELEASE_PAIR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
