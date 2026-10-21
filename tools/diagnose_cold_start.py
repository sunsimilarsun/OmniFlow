#!/usr/bin/env python3
"""Diagnose Android launch-to-first-frame latency of OmniFlow's native Router.

On a connected, unlocked phone, run:
  python3 tools/diagnose_cold_start.py --samples 10 --output startup-p06.csv

Runs am start -S -W for each cold sample, then captures the application's
existing OmniFlowStartup log markers. The Android ActivityManager TotalTime is
not the elapsed time of a literal icon tap. The onCreate-relative app markers
cannot by themselves explain the OS/process time preceding the Activity.
Use a profile/release-mode APK for decision-grade comparisons.
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import statistics
import subprocess
import sys
import time
import uuid
from pathlib import Path

from benchmark_router_startup import parse_start

DEFAULT_COMPONENT = "dev.omniflow.omniflow/.RouterEntryActivity"
STAGE_PATTERN = re.compile(r"stage=([a-z_]+)\s+elapsed_ms=(\d+)")
STAGES = (
    "on_create", "view_attached", "first_predraw", "first_frame_posted",
    "first_window_focus", "rules_load_begin", "rules_ready",
    "rules_empty", "rules_error",
)


def parse_stages(logcat: str, marker: str) -> dict[str, int | None]:
    """Accept only lines after this invocation's unique marker."""
    result: dict[str, int | None] = {key: None for key in STAGES}
    pos = logcat.rfind(marker)
    if pos < 0:
        return result
    for line in logcat[pos + len(marker):].splitlines():
        if "OmniFlowStartup" not in line:
            continue
        match = STAGE_PATTERN.search(line)
        if match and match.group(1) in result:
            result[match.group(1)] = int(match.group(2))
    return result


def stats(values: list[int]) -> dict[str, float | int | None]:
    if not values:
        return {"count": 0, "median_ms": None, "p90_ms": None}
    sorted_values = sorted(values)
    rank = max(0, (9 * len(sorted_values) + 9) // 10 - 1)
    return {
        "count": len(values),
        "median_ms": statistics.median(sorted_values),
        "p90_ms": sorted_values[rank],
    }


def adb(arguments: list[str], serial: str | None, timeout: int = 90) -> str:
    command = ["adb"] + (["-s", serial] if serial else []) + arguments
    try:
        proc = subprocess.run(
            command, text=True, capture_output=True, timeout=timeout,
            encoding="utf-8", errors="replace", check=False,
        )
    except FileNotFoundError as err:
        raise RuntimeError("adb 未安装或不在 PATH") from err
    if proc.returncode != 0:
        raise RuntimeError(f"{' '.join(command)} failed: {proc.stderr or proc.stdout}")
    return proc.stdout


def run(serial: str | None, component: str, samples: int,
        settle: float, output: Path) -> None:
    package = component.split("/", 1)[0]
    if not adb(["shell", "pm", "path", package], serial).strip():
        raise RuntimeError(f"{package} is not installed on the device")
    rows: list[dict[str, object]] = []
    output.parent.mkdir(parents=True, exist_ok=True)

    for index in range(1, samples + 1):
        marker = "OF_START_" + uuid.uuid4().hex
        adb(["shell", "log", "-p", "i", "-t", "OmniFlowBench", marker], serial)
        launch = parse_start(adb(
            ["shell", "am", "start", "-S", "-W", "-n", component],
            serial, timeout=120,
        ))
        time.sleep(settle)
        logcat = adb(
            ["logcat", "-d", "-v", "brief", "-s",
             "OmniFlowBench:I", "OmniFlowStartup:I", "*:S"],
            serial, timeout=30,
        )
        stages = parse_stages(logcat, marker)
        row: dict[str, object] = {
            "sample": index,
            "activity_total_ms": launch["TotalTime"],
            "activity_this_ms": launch["ThisTime"],
            "activity_wait_ms": launch["WaitTime"],
        }
        row.update({f"{stage}_ms": stages[stage] for stage in STAGES})
        rows.append(row)
        with output.open("w", newline="", encoding="utf-8") as file:
            writer = csv.DictWriter(file, fieldnames=rows[0].keys())
            writer.writeheader()
            writer.writerows(rows)
        print(
            f"cold {index:02d}: ActivityManager={launch['TotalTime']}ms, "
            f"first_predraw={stages['first_predraw']}ms from Activity init, "
            f"rules_ready={stages['rules_ready']}ms"
        )
    fields = ["activity_total_ms"] + [f"{stage}_ms" for stage in STAGES]
    summary = {
        field: stats([int(r[field]) for r in rows if r[field] is not None])
        for field in fields
    }
    report = output.with_suffix(".json")
    report.write_text(
        json.dumps(
            {
                "component": component, "samples": samples, "summary": summary,
                "caveats": [
                    "Android ActivityManager TotalTime is not literal icon-tap latency.",
                    "App stage elapsed_ms is relative to Activity construction only.",
                    "Missing stages mean absent/dropped logs; not 0ms timings.",
                    "P0.6 first-frame-posted is an app callback, not display-vsync proof.",
                    "Debug APK is suitable for smoke testing, not final performance claims.",
                ],
            }, ensure_ascii=False, indent=2,
        ) + "\n", encoding="utf-8",
    )
    print(f"\nCSV: {output} | JSON: {report}")
    print("Check first_predraw vs ActivityManager, then investigate OS/process startup "
          "if most delay occurs before Activity code.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial")
    parser.add_argument("--component", default=DEFAULT_COMPONENT)
    parser.add_argument("--samples", type=int, default=10)
    parser.add_argument("--settle", type=float, default=1.0,
                        help="seconds to allow rule-loading log markers after first draw")
    parser.add_argument("--output", type=Path, default=Path("startup-p06.csv"))
    args = parser.parse_args()
    if args.samples < 1 or args.settle < 0.2:
        parser.error("samples must be >= 1 and settle must be >= 0.2s")
    try:
        run(args.serial, args.component, args.samples, args.settle, args.output)
    except (ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(f"COLD_START_DIAGNOSIS_FAILED: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
