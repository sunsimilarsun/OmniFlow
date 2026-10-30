#!/usr/bin/env python3
"""Verify a signed Notes ZIP against an actual compatible Core APK.

This is artifact/signature/ABI preflight; it does not execute Android ART, SAF
providers or the generic host lifecycle. Reuses the existing signature helper
without changing the browser's release verifier or the Core ABI.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

from verify_zip_release_pair import (
    ReleasePairRejected, checked_command, inspect_core_apk,
    parse_apk_signer, parse_badging, parse_jar_signer,
)


def inspect_notes_zip(path: Path, core_version: int) -> dict:
    try:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            if len(names) != len({name.casefold() for name in names}):
                raise ReleasePairRejected("Duplicate Notes ZIP member")
            if not {"module.json", "classes.dex", "META-INF/MANIFEST.MF"}.issubset(names):
                raise ReleasePairRejected("Missing Notes manifest, DEX or JAR signature")
            if not any(n.startswith("META-INF/") and n.endswith(".SF") for n in names):
                raise ReleasePairRejected("Notes ZIP is unsigned")
            if not any(n.startswith("META-INF/") and n.endswith((".RSA", ".EC")) for n in names):
                raise ReleasePairRejected("Notes ZIP certificate is missing")
            if len(names) > 128 or path.stat().st_size > 32 * 1024 * 1024:
                raise ReleasePairRejected("Notes ZIP exceeds host limits")
            raw = archive.read("module.json")
            if len(raw) > 4096:
                raise ReleasePairRejected("Notes ZIP manifest too large")
            manifest = json.loads(raw.decode("utf-8"))
            if not isinstance(manifest, dict):
                raise ReleasePairRejected("Notes ZIP manifest is not an object")
    except ReleasePairRejected:
        raise
    except (OSError, zipfile.BadZipFile, ValueError, UnicodeError) as exc:
        raise ReleasePairRejected("Notes ZIP could not be inspected") from exc
    expected_fields = {
        "schemaVersion", "id", "versionCode", "minCoreVersionCode",
        "interfaceVersion", "entryClass",
    }
    if set(manifest) != expected_fields:
        raise ReleasePairRejected("Unknown Notes ZIP manifest fields")
    if (type(manifest["schemaVersion"]) is not int or manifest["schemaVersion"] != 1
            or manifest["id"] != "notes"
            or type(manifest["versionCode"]) is not int or manifest["versionCode"] < 1
            or type(manifest["minCoreVersionCode"]) is not int
            or manifest["minCoreVersionCode"] != 13
            or core_version < manifest["minCoreVersionCode"]
            or manifest["interfaceVersion"] != 1
            or manifest["entryClass"] != "dev.omniflow.modules.HostedModuleEntry"):
        raise ReleasePairRejected("Notes ZIP requires Core 13 or newer with ZIP ABI v1")
    return {"moduleId": "notes", "moduleVersion": manifest["versionCode"],
            "minCoreVersionCode": 13, "entryClass": manifest["entryClass"]}


def verify(core_apk: Path, notes_zip: Path, *, aapt: Path, apksigner: Path,
           expected_core_sha256: str | None = None) -> dict:
    core = inspect_core_apk(core_apk)
    core_version = parse_badging(checked_command(str(aapt), "dump", "badging", str(core_apk)))
    notes = inspect_notes_zip(notes_zip, core_version)
    actual_apk_sha = hashlib.sha256(core_apk.read_bytes()).hexdigest()
    if expected_core_sha256 and actual_apk_sha != expected_core_sha256:
            raise ReleasePairRejected("Core APK bytes do not match expected SHA-256")
    apk_cert = parse_apk_signer(
        checked_command(str(apksigner), "verify", "--print-certs", str(core_apk))
    )
    output = checked_command("jarsigner", "-J-Duser.language=en", "-verify",
                             "-verbose", "-certs", str(notes_zip))
    if "jar verified." not in output.lower() or re.search(
        r"\bunsigned\s+entr(?:y|ies)\b", output, re.IGNORECASE
    ):
        raise ReleasePairRejected("Notes ZIP contains unsigned or unverified entries")
    jar_cert = parse_jar_signer(
        checked_command("keytool", "-J-Duser.language=en", "-printcert", "-jarfile",
                        str(notes_zip))
    )
    if apk_cert != jar_cert:
        raise ReleasePairRejected("Core APK and Notes ZIP signing certificates differ")
    return {
        "coreVersionCode": core_version,
        "coreSha256": actual_apk_sha, "coreBytes": core_apk.stat().st_size,
        "notesSha256": hashlib.sha256(notes_zip.read_bytes()).hexdigest(),
        "notesBytes": notes_zip.stat().st_size,
        "certificateSha256": apk_cert, **core, **notes,
        "signedJarChecked": True, "androidDeviceTested": False,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core-apk", "notes-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--expected-core-sha256")
    args = parser.parse_args()
    try:
        info = verify(args.core_apk, args.notes_zip, aapt=args.aapt,
                      apksigner=args.apksigner,
                      expected_core_sha256=args.expected_core_sha256)
        args.output.write_text(json.dumps(info, ensure_ascii=False, indent=2) + "\n",
                               encoding="utf-8")
        print("NOTES_CORE_PAIR_VERIFIED; ART / SAF NOT EXECUTED")
        return 0
    except (ReleasePairRejected, OSError) as exc:
        print("NOTES_CORE_PAIR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
