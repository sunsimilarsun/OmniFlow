#!/usr/bin/env python3
"""Check a locally built ARM64 Release Core APK + signed Browser ZIP pair.

This is an artifact identity/ABI gate, not an Android-device or runtime test.
The caller supplies installed Android SDK/JDK tools; keys never enter this script.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import zipfile


class ReleasePairRejected(ValueError):
    pass


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inspect_core_apk(path: Path) -> dict:
    try:
        with zipfile.ZipFile(path) as apk:
            entries = apk.namelist()
    except (OSError, zipfile.BadZipFile) as exc:
        raise ReleasePairRejected("Invalid Core APK archive") from exc
    if "AndroidManifest.xml" not in entries or "classes.dex" not in entries:
        raise ReleasePairRejected("Missing Core APK manifest/DEX")
    native = [n for n in entries if n.startswith("lib/") and n.endswith(".so")]
    if not native or any(not n.startswith("lib/arm64-v8a/") for n in native):
        raise ReleasePairRejected("Core APK must contain ARM64 libraries only")
    required = {"lib/arm64-v8a/libflutter.so", "lib/arm64-v8a/libapp.so"}
    if not required.issubset(entries):
        raise ReleasePairRejected("Core ARM64 Flutter AOT libraries missing")
    return {"abi": "arm64-v8a", "nativeLibraries": len(native)}


def parse_badging(output: str) -> int:
    match = re.search(
        r"^package:\s+name='dev\.omniflow\.omniflow'\s+versionCode='([1-9]\d*)'",
        output, re.MULTILINE,
    )
    if match is None:
        raise ReleasePairRejected("Unexpected Core package/version in aapt")
    if "application-debuggable" in output:
        raise ReleasePairRejected("Debuggable APK is not a Release artifact")
    return int(match.group(1))


def parse_apk_signer(output: str) -> str:
    digests = re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", output)
    if len(digests) != 1:
        raise ReleasePairRejected("Expected exactly one APK signer certificate")
    return digests[0].lower()


def parse_jar_signer(output: str) -> str:
    digests = re.findall(r"\bSHA256:\s*((?:[0-9a-fA-F]{2}:){31}[0-9a-fA-F]{2})", output)
    if len(digests) != 1:
        raise ReleasePairRejected("Expected exactly one ZIP signer certificate")
    return digests[0].replace(":", "").lower()


def inspect_browser_zip(path: Path, core_version: int) -> dict:
    try:
        with zipfile.ZipFile(path) as jar:
            names = jar.namelist()
            signature = any(n.startswith("META-INF/") and n.endswith(".SF") for n in names)
            certificate = any(n.startswith("META-INF/") and
                              n.endswith((".RSA", ".EC")) for n in names)
            if len(names) != len({name.casefold() for name in names}):
                raise ReleasePairRejected("Duplicate Browser ZIP entry")
            if not signature or not certificate:
                raise ReleasePairRejected("Unsigned Browser ZIP")
            if "module.json" not in names or "classes.dex" not in names:
                raise ReleasePairRejected("Missing Browser ZIP manifest/DEX")
            manifest = json.loads(jar.read("module.json"))
            if not isinstance(manifest, dict):
                raise ReleasePairRejected("Browser ZIP manifest must be an object")
    except (OSError, zipfile.BadZipFile, UnicodeError, json.JSONDecodeError) as exc:
        raise ReleasePairRejected("Invalid Browser ZIP archive") from exc
    expected = {
        "schemaVersion", "id", "versionCode", "minCoreVersionCode",
        "interfaceVersion", "entryClass",
    }
    if set(manifest) != expected:
        raise ReleasePairRejected("Unknown Browser ZIP manifest field")
    if (manifest["schemaVersion"] != 1 or manifest["id"] != "browser" or
        manifest["interfaceVersion"] != 1 or
        manifest["entryClass"] != "dev.omniflow.omniflow.BrowserZipEntry" or
        type(manifest["versionCode"]) is not int or manifest["versionCode"] <= 0 or
        type(manifest["minCoreVersionCode"]) is not int or
        manifest["minCoreVersionCode"] < 10 or
        manifest["minCoreVersionCode"] > core_version):
        raise ReleasePairRejected("Browser ZIP ABI/Core version mismatch")
    return {"moduleId": "browser", "moduleVersion": manifest["versionCode"],
            "minCoreVersionCode": manifest["minCoreVersionCode"]}


def checked_command(*args: str) -> str:
    try:
        result = subprocess.run(args, check=True, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, text=True, errors="replace")
        return result.stdout + "\n" + result.stderr
    except (OSError, subprocess.CalledProcessError) as exc:
        raise ReleasePairRejected("Required signature/build-tool check failed") from exc


def verify(apk: Path, module_zip: Path, *, aapt: Path, apksigner: Path) -> dict:
    core = inspect_core_apk(apk)
    version = parse_badging(checked_command(str(aapt), "dump", "badging", str(apk)))
    browser = inspect_browser_zip(module_zip, version)
    apk_signer = parse_apk_signer(
        checked_command(str(apksigner), "verify", "--print-certs", str(apk))
    )
    verification = checked_command("jarsigner", "-verify", str(module_zip))
    if "jar verified." not in verification.lower():
        raise ReleasePairRejected("Browser ZIP signature verification was not conclusive")
    zip_signer = parse_jar_signer(
        checked_command("keytool", "-printcert", "-jarfile", str(module_zip))
    )
    if apk_signer != zip_signer:
        raise ReleasePairRejected("Core APK and Browser ZIP certificates differ")
    return {
        "coreVersionCode": version,
        "coreSha256": sha256(apk), "coreBytes": apk.stat().st_size,
        "browserSha256": sha256(module_zip), "browserBytes": module_zip.stat().st_size,
        "certificateSha256": apk_signer, **core, **browser,
        "deviceTested": False,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "module-zip", "aapt", "apksigner", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        value = verify(args.apk, args.module_zip,
                       aapt=args.aapt, apksigner=args.apksigner)
        args.output.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n",
                               encoding="utf-8")
        print("RELEASE_PAIR_VERIFIED (device test NOT RUN)")
        return 0
    except (ReleasePairRejected, OSError) as exc:
        print("RELEASE_PAIR_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
