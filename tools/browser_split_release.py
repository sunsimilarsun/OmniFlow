#!/usr/bin/env python3
"""Create an unsigned Browser split offer after verifying signed base/split APKs.

This is release BUILD tooling. It never installs APKs and never downloads code.
A network index still needs independent authenticity verification on Android.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlsplit
import zipfile

PACKAGE = "dev.omniflow.omniflow"
SPLIT = "browser"
MAX_BYTES = 200 * 1024 * 1024
PREFIX = "/sunsimilarsun/OmniFlow/releases/download/"
HEX64 = re.compile(r"[0-9a-f]{64}\Z")


class Refused(ValueError):
    pass


def official_url(value: str) -> bool:
    try:
        parsed = urlsplit(value)
        tail = parsed.path.removeprefix(PREFIX)
        parts = tail.split("/")
        return (parsed.scheme == "https" and parsed.hostname == "github.com"
                and parsed.netloc == "github.com" and not parsed.query
                and not parsed.fragment and parsed.path.startswith(PREFIX)
                and len(parts) == 2 and all(p not in ("", ".", "..") for p in parts)
                and "%" not in parsed.path and "//" not in parsed.path)
    except ValueError:
        return False


def metadata(apk: Path, *, limit: int = MAX_BYTES) -> tuple[str, int]:
    if apk.is_symlink() or not apk.is_file():
        raise Refused("APK must be a regular non-symlink file")
    size = apk.stat().st_size
    if not (0 < size <= limit):
        raise Refused("APK empty or exceeds bounded size")
    try:
        with zipfile.ZipFile(apk) as package:
            if "AndroidManifest.xml" not in package.namelist():
                raise Refused("APK has no Android manifest")
    except (zipfile.BadZipFile, OSError) as exc:
        raise Refused("APK is not a readable ZIP") from exc
    digest = hashlib.sha256()
    counted = 0
    with apk.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            counted += len(chunk)
            if counted > limit:
                raise Refused("APK changed or grew during read")
            digest.update(chunk)
    if counted != size or apk.stat().st_size != size:
        raise Refused("APK changed during verification")
    return digest.hexdigest(), size


def run_tool(args: list[str]) -> str:
    try:
        completed = subprocess.run(args, check=False, capture_output=True,
                                   text=True, timeout=40)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise Refused("Required Android SDK tool unavailable") from exc
    if completed.returncode != 0:
        raise Refused("Android SDK verification failed: " + args[0])
    if len(completed.stdout) > 128_000:
        raise Refused("Unbounded Android SDK output")
    return completed.stdout


def apk_identity(path: Path, aapt: str, apksigner: str) -> dict:
    output = run_tool([aapt, "dump", "badging", str(path)])
    first = next((line for line in output.splitlines() if line.startswith("package: ")), "")
    fields = dict(re.findall(r"([a-zA-Z]+)='([^']*)'", first))
    if not fields.get("name") or not (fields.get("versionCode") or "").isdigit():
        raise Refused("Missing signed APK package metadata")
    signed = run_tool([apksigner, "verify", "--verbose", "--print-certs", str(path)])
    certs = set(re.findall(r"Signer #\d+ certificate SHA-256 digest:\s*([0-9A-Fa-f]{64})", signed))
    certs = {cert.lower() for cert in certs}
    if not certs or len(certs) > 4 or not all(HEX64.fullmatch(v) for v in certs):
        raise Refused("Missing or invalid APK signing certificate fingerprint")
    return {"packageName": fields["name"], "versionCode": int(fields["versionCode"]),
            "splitName": fields.get("split", ""), "signerSha256": sorted(certs)}


def create_offer(base: Path, split: Path, *, aapt: str = "aapt",
                 apksigner: str = "apksigner", url: str | None = None,
                 module_id: str = "browser", split_name: str = "browser") -> dict:
    if (module_id, split_name) not in {("browser", "browser"), ("media", "media")}:
        raise Refused("Unknown or mismatched signed module identity")
    if url is not None and not official_url(url):
        raise Refused("Network URL must be an exact official release asset")
    base_sha, base_size = metadata(base)
    sha, size = metadata(split)
    root = apk_identity(base, aapt, apksigner)
    part = apk_identity(split, aapt, apksigner)
    if metadata(base) != (base_sha, base_size) or metadata(split) != (sha, size):
        raise Refused("APK changed between hashing and signature verification")
    if root["packageName"] != PACKAGE or root["splitName"]:
        raise Refused("Base APK package name/split identity invalid")
    if part["packageName"] != PACKAGE or part["splitName"] != split_name:
        raise Refused("Expected the signed browser split APK")
    if root["versionCode"] != part["versionCode"] or root["versionCode"] <= 0:
        raise Refused("Split and base versionCode mismatch")
    if root["signerSha256"] != part["signerSha256"]:
        raise Refused("Split and base signing certificates mismatch")
    return {"schemaVersion": 1, "moduleId": module_id, "format": "android_split_apk",
            **part, "sha256": sha, "sizeBytes": size, "source": "network" if url else "local",
            "downloadUrl": url, "trustedNetworkIndex": False}


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--base", type=Path, required=True)
    ap.add_argument("--split", type=Path, required=True)
    ap.add_argument("--aapt", default="aapt")
    ap.add_argument("--apksigner", default="apksigner")
    ap.add_argument("--url", help="Official release URL (no download is performed)")
    ap.add_argument("--output", type=Path, help="Write a new offer JSON, never overwrite")
    args = ap.parse_args(argv)
    try:
        offer = create_offer(args.base, args.split, aapt=args.aapt,
                             apksigner=args.apksigner, url=args.url)
        encoded = json.dumps(offer, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
        if args.output:
            with args.output.open("x", encoding="utf-8") as stream:
                stream.write(encoded)
        else:
            sys.stdout.write(encoded)
    except (Refused, OSError) as exc:
        print("REFUSED: " + str(exc), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
