#!/usr/bin/env python3
"""Local-only Search APK accounting and opt-in device measurements. No CI/install/wipe."""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import re
import subprocess
import time
import zipfile
from collections import defaultdict
from pathlib import Path

PACKAGE = "dev.omniflow.search"
COMPONENT = PACKAGE + "/dev.omniflow.omniflow.SearchMainActivity"


def percentile(values: list[float], percent: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * percent / 100) - 1)]


def apk_report(path: Path) -> dict:
    groups: dict[str, dict[str, int]] = defaultdict(lambda: {"compressed": 0, "uncompressed": 0, "entries": 0})
    abis: set[str] = set()
    with zipfile.ZipFile(path) as archive:
        for entry in archive.infolist():
            if entry.is_dir():
                continue
            name = entry.filename
            if name.endswith(".dex"):
                group = "dex"
            elif name.startswith("lib/"):
                group = "native"
                if len(name.split("/")) >= 3:
                    abis.add(name.split("/")[1])
            elif name.startswith("res/") or name == "resources.arsc":
                group = "resources"
            elif name.startswith("assets/"):
                group = "assets"
            else:
                group = "other"
            groups[group]["compressed"] += entry.compress_size
            groups[group]["uncompressed"] += entry.file_size
            groups[group]["entries"] += 1
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    size = path.stat().st_size
    payload = sum(group["compressed"] for group in groups.values())
    return {"file": path.name, "bytes": size, "sha256": digest,
            "groups": dict(groups), "zip_and_signing_overhead_bytes": size - payload,
            "native_abis": sorted(abis),
            "note": "No native_abis means ABI filtering cannot shrink this APK. Signing is not verified by this report."}


def startup_total_ms(output: str) -> float:
    if not re.search(r"^Status:\s*ok\s*$", output, re.M):
        raise ValueError("am start did not report Status: ok")
    match = re.search(r"^TotalTime:\s*(\d+)\s*$", output, re.M)
    if not match:
        raise ValueError("No TotalTime sample; do not treat a missing value as zero")
    return float(match.group(1))


def frame_report(text: str, refresh_hz: float) -> dict:
    if not math.isfinite(refresh_hz) or refresh_hz <= 0:
        raise ValueError("refresh_hz must be finite and positive")
    headers: list[str] | None = None
    duration: list[float] = []
    discarded = 0
    for line in text.splitlines():
        fields = line.strip().strip(",").split(",")
        if "Flags" in fields and "IntendedVsync" in fields and "FrameCompleted" in fields:
            headers = fields
            continue
        if headers is None or len(fields) != len(headers):
            continue
        row = dict(zip(headers, fields))
        try:
            flags = int(row["Flags"])
            start = int(row["IntendedVsync"])
            end = int(row["FrameCompleted"])
        except (ValueError, KeyError):
            continue
        if flags != 0 or start <= 0 or end < start or end >= 9_000_000_000_000_000_000:
            discarded += 1
            continue
        duration.append((end - start) / 1_000_000)
    budget = 1000 / refresh_hz
    return {"frame_samples": len(duration), "discarded_samples": discarded,
            "p50_frame_ms": percentile(duration, 50), "p95_frame_ms": percentile(duration, 95),
            "assumed_refresh_hz": refresh_hz, "frame_budget_ms": budget,
            "over_budget_proxy_fraction": sum(x > budget for x in duration) / len(duration) if duration else None,
            "note": "Aggregates gfxinfo windows. Render duration is NOT display FPS; the over-budget fraction is NOT FrameTimeline jank. Variable refresh rates require a trace."}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--baseline-apk", type=Path)
    parser.add_argument("--serial", help="Explicit authorized ADB device")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--measure-startup", action="store_true", help="Opt in: repeatedly force-stop and launch ONLY OmniFlow Search; no data clearing")
    parser.add_argument("--iterations", type=int, default=10)
    parser.add_argument("--collect-frames", action="store_true", help="Read frames after a manual test; does not reset counters")
    parser.add_argument("--refresh-hz", type=float, help="Observed/selected display rate, only used as a frame-budget assumption")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.baseline_apk and not args.apk:
        parser.error("--baseline-apk requires --apk")
    if not (args.apk or args.measure_startup or args.collect_frames):
        parser.error("Choose --apk or an explicit device measurement")
    if (args.measure_startup or args.collect_frames) and not args.serial:
        parser.error("Device operations require --serial")
    if not 1 <= args.iterations <= 100:
        parser.error("--iterations must be 1..100")
    if args.collect_frames and (args.refresh_hz is None or not math.isfinite(args.refresh_hz) or args.refresh_hz <= 0):
        parser.error("--collect-frames requires a positive --refresh-hz")
    report: dict = {"schema_version": 1, "package": PACKAGE, "measurements": {}}
    if args.apk:
        report["apk"] = apk_report(args.apk)
    if args.baseline_apk:
        report["baseline_apk"] = apk_report(args.baseline_apk)
        report["apk_delta_bytes"] = report["apk"]["bytes"] - report["baseline_apk"]["bytes"]

    def adb(*parts: str) -> str:
        result = subprocess.run([args.adb, "-s", args.serial, *parts], check=True,
                                capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
        return result.stdout

    if args.measure_startup or args.collect_frames:
        if adb("get-state").strip() != "device":
            raise RuntimeError("ADB device is not authorized/ready")
        report["device"] = {"model": adb("shell", "getprop", "ro.product.model").strip(),
                            "sdk": adb("shell", "getprop", "ro.build.version.sdk").strip()}
        package = adb("shell", "dumpsys", "package", PACKAGE)
        report["installed_version"] = re.findall(r"version(?:Code|Name)=[^\s]+", package)
        if not report["installed_version"]:
            raise RuntimeError("Search installation/version could not be verified")
    if args.measure_startup:
        samples = []
        for _ in range(args.iterations):
            adb("shell", "am", "force-stop", PACKAGE)
            output = adb("shell", "am", "start", "-W", "-n", COMPONENT,
                         "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")
            samples.append(startup_total_ms(output))
            time.sleep(0.5)
        report["measurements"]["process_cold_start"] = {
            "samples_ms": samples, "p50_ms": percentile(samples, 50), "p95_ms": percentile(samples, 95),
            "note": "am start TotalTime; process-cold, filesystem caches retained. NOT keyboard-ready time or fully-drawn time."}
    if args.collect_frames:
        report["measurements"]["rendering"] = frame_report(
            adb("shell", "dumpsys", "gfxinfo", PACKAGE, "framestats"), args.refresh_hz)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(str(args.out))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        raise SystemExit(f"Measurement failed; no success claim: {error}") from error
