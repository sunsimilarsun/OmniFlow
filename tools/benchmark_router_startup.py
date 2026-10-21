#!/usr/bin/env python3
"""Measure OmniFlow's native Router Entry on a connected Android device.

Standard-library only. Uses adb ActivityManager timings (TTID approximation),
not Python wall-clock latency. Requires a locally installed APK, an unlocked
device, and USB debugging. Does not attempt to compile or install anything.

Warm semantics: finish router Activity with Back while the process can survive.
Hot semantics: send Home, then resume the existing Activity with am start.
Use release/profile builds for performance comparisons; debug is smoke-only.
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
from pathlib import Path

DEFAULT_PACKAGE = "dev.omniflow.omniflow"
DEFAULT_ACTIVITY = f"{DEFAULT_PACKAGE}/.RouterEntryActivity"
TIME_PATTERN = re.compile(r"^\s*(Status|ThisTime|TotalTime|WaitTime):\s*(.*?)\s*$", re.M)


def parse_start(output: str) -> dict[str, int | str | None]:
    """Read the documented am start -W output; zero is valid for a hot launch."""
    fields = dict(TIME_PATTERN.findall(output))
    if fields.get("Status") != "ok":
        raise ValueError(f"Unexpected ActivityManager status: {fields.get('Status')!r}\n{output}")
    result: dict[str, int | str | None] = {"status": "ok"}
    for field in ("ThisTime", "TotalTime", "WaitTime"):
        value = fields.get(field)
        if value is None:
            result[field] = None  # Android may omit ThisTime on hot re-entry
        elif value.isdecimal():
            result[field] = int(value)
        else:
            raise ValueError(f"Unexpected {field}: {value!r}")
    if result["TotalTime"] is None and result["WaitTime"] is None:
        raise ValueError(f"No timing fields in am start -W output:\n{output}")
    return result


def adb(args: list[str], serial: str | None, timeout: int = 50) -> str:
    command = ["adb"]
    if serial:
        command += ["-s", serial]
    command += args
    process = subprocess.run(
        command, capture_output=True, text=True, encoding="utf-8",
        errors="replace", timeout=timeout, check=False,
    )
    if process.returncode != 0:
        raise RuntimeError(
            f"adb exited {process.returncode}: {' '.join(command)}\n"
            f"{process.stderr or process.stdout}"
        )
    return process.stdout


def launch(component: str, serial: str | None, cold: bool) -> dict[str, int | str | None]:
    flags = ["shell", "am", "start", "-W"]
    if cold:
        flags.append("-S")  # force-stop the process before this cold launch
    flags += ["-n", component]
    return parse_start(adb(flags, serial, timeout=90))


def summarize(rows: list[dict[str, object]]) -> dict[str, dict[str, float | int | None]]:
    stats: dict[str, dict[str, float | int | None]] = {}
    for kind in ("cold", "warm", "hot"):
        vals = [
            int(row["total_ms"])
            for row in rows
            if row["mode"] == kind and row["total_ms"] is not None
        ]
        ordered = sorted(vals)
        stats[kind] = {
            "count": len(ordered),
            "median_total_ms": statistics.median(ordered) if ordered else None,
            "p90_total_ms": ordered[max(0, (9 * len(ordered) + 9) // 10 - 1)]
            if ordered else None,
        }
    return stats


def benchmark(serial: str | None, component: str, samples: int, settle: float,
              csv_path: Path) -> dict[str, dict[str, float | int | None]]:
    package = component.split("/", 1)[0]
    if not adb(["shell", "pm", "path", package], serial).strip():
        raise RuntimeError(f"{package} is not installed on the selected device")
    rows: list[dict[str, object]] = []
    csv_path.parent.mkdir(parents=True, exist_ok=True)
    print(f"Device: {serial or 'adb default'} | component: {component}")
    print("Only ActivityManager timings are included. Check startup logcat stages separately.")
    for sample in range(1, samples + 1):
        for mode in ("cold", "warm", "hot"):
            if mode == "warm":
                adb(["shell", "input", "keyevent", "KEYCODE_BACK"], serial)
                time.sleep(settle)
            elif mode == "hot":
                adb(["shell", "input", "keyevent", "KEYCODE_HOME"], serial)
                time.sleep(settle)
            result = launch(component, serial, cold=(mode == "cold"))
            row = {
                "sample": sample,
                "mode": mode,
                "total_ms": result["TotalTime"],
                "this_ms": result["ThisTime"],
                "wait_ms": result["WaitTime"],
            }
            rows.append(row)
            with csv_path.open("w", encoding="utf-8", newline="") as stream:
                writer = csv.DictWriter(stream, fieldnames=list(row.keys()))
                writer.writeheader()
                writer.writerows(rows)
            print(f"{sample:02d} {mode:4s}: total={result['TotalTime']}ms "
                  f"this={result['ThisTime']}ms wait={result['WaitTime']}ms")
            time.sleep(settle)
    return summarize(rows)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="adb device serial (for multiple connected devices)")
    parser.add_argument("--component", default=DEFAULT_ACTIVITY,
                        help="package/Activity for the Router Entry")
    parser.add_argument("--samples", type=int, default=8, help="number of cold/warm/hot triplets")
    parser.add_argument("--settle", type=float, default=1.0,
                        help="seconds for entry, Back and Home to settle")
    parser.add_argument("--output", type=Path, default=Path("router-startup.csv"))
    options = parser.parse_args()
    if options.samples < 1 or options.settle < 0.2:
        parser.error("--samples must be >=1 and --settle must be >=0.2")
    try:
        stats = benchmark(options.serial, options.component, options.samples,
                          options.settle, options.output)
        summary_file = options.output.with_suffix(".json")
        summary_file.write_text(
            json.dumps(
                {"component": options.component, "samples": options.samples,
                 "summary": stats, "note": "ActivityManager timing only, not rules-ready TTFD."},
                ensure_ascii=False, indent=2,
            ) + "\n", encoding="utf-8",
        )
        print(json.dumps(stats, indent=2, ensure_ascii=False))
        print(f"CSV: {options.output} | summary: {summary_file}")
        print("For rules-ready stage: adb logcat -d -s OmniFlowStartup:I '*:S'")
        return 0
    except (RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"BENCHMARK_FAILED: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
