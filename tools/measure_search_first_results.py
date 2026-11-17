#!/usr/bin/env python3
"""Summarize same-device in-process Search perftest JSON; never runs ADB or builds.

Draw is the current result's about-to-draw traversal, not physical presentation.
frame_commit is swap-chain submission. Retain incomplete/censored sample counts.
"""
from __future__ import annotations
import argparse
import json
import math
from pathlib import Path

STAGES = ("input", "query_enqueued", "worker_start", "first_batch", "presentation",
          "first_result_draw", "frame_commit", "desired_result_draw", "first_screen_icons_draw",
          "all_sources_complete", "all_results_bound")


def percentile(values: list[float], percentage: int) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * percentage / 100) - 1)]


def sample_metrics(sample: dict) -> dict:
    events = sample.get("events", [])
    starts = [event for event in events if event.get("stage") == "input"]
    if not starts:
        return {"id": sample["id"], "status": "missing_input_hook", "metrics_ms": {}}
    latest = starts[-1]
    start = latest["input_at_ns"]
    if not isinstance(start, int) or start <= 0:
        raise ValueError("Invalid monotonic input timestamp")
    if any(event["input_at_ns"] != start for event in starts):
        raise ValueError("Same sample refresh reset input_at_ns; comparison would hide waiting")
    # A draw that was current when it happened remains the first result even if a same-input
    # refresh begins later. Conversely, a late old-generation draw cannot satisfy a new query.
    valid_draws = []
    for index, begin in enumerate(starts):
        generation_events = [e for e in events if e["generation"] == begin["generation"]]
        invalidated_at = [e["at_ns"] for e in generation_events if e["stage"] == "superseded"]
        invalidated_at += [e["at_ns"] for e in starts[index + 1:]]
        deadline = min(invalidated_at) if invalidated_at else None
        valid_draws.extend(e for e in generation_events if e["stage"] == "first_result_draw"
                           and e["at_ns"] >= begin["at_ns"]
                           and (deadline is None or e["at_ns"] < deadline))
    chosen_draw = min(valid_draws, key=lambda e: e["at_ns"]) if valid_draws else None
    generation = chosen_draw["generation"] if chosen_draw else latest["generation"]
    selected = [event for event in events if event["generation"] == generation]
    invalidations = [e["at_ns"] for e in selected if e["stage"] == "superseded"]
    chosen_begin = next(e for e in starts if e["generation"] == generation)
    invalidations += [e["at_ns"] for e in starts if e["at_ns"] > chosen_begin["at_ns"]]
    deadline = min(invalidations) if invalidations else None
    first: dict[str, int] = {}
    for event in selected:
        if event["sample"] != sample["id"] or event["input_at_ns"] != start:
            raise ValueError("Cross-sample or mixed-input event")
        at = event["at_ns"]
        if not isinstance(at, int) or at < start:
            raise ValueError("Event precedes the input timestamp")
        if deadline is not None and at >= deadline and event["stage"] != "superseded":
            continue
        first.setdefault(event["stage"], at)
    for earlier, later in (("query_enqueued", "worker_start"), ("worker_start", "first_batch"),
                           ("first_result_draw", "frame_commit")):
        if earlier in first and later in first and first[later] < first[earlier]:
            raise ValueError(f"Nonmonotonic {earlier} -> {later}")
    valid = chosen_draw is not None
    if not valid:
        first.pop("first_result_draw", None)
        first.pop("frame_commit", None)
    metrics = {f"input_to_{stage}_ms": (first[stage] - start) / 1_000_000
               for stage in STAGES if stage in first}
    if "query_enqueued" in first and "worker_start" in first:
        metrics["worker_queue_wait_ms"] = (first["worker_start"] - first["query_enqueued"]) / 1_000_000
    return {"id": sample["id"], "status": "ok" if valid else "no_current_result",
            "reported_status": sample.get("status"), "generation": generation,
            "refresh_generations": len(starts) - 1, "metrics_ms": metrics}


def summarize(report: dict) -> dict:
    if report.get("schema_version") != 1 or report.get("package") != "dev.omniflow.search.perftest":
        raise ValueError("Expected schema 1 isolated perftest report")
    if not isinstance(report.get("samples"), list):
        raise ValueError("Missing samples; setup failures are not successful measurements")
    groups: dict[str, list[dict]] = {}
    for sample in report["samples"]:
        groups.setdefault(sample["case"], []).append(sample_metrics(sample))
    result = {}
    for case, rows in groups.items():
        valid = [row for row in rows if row["status"] == "ok"]
        names = sorted({name for row in valid for name in row["metrics_ms"]})
        result[case] = {
            "attempted": len(rows), "valid_current_result": len(valid),
            "incomplete": len(rows) - len(valid),
            "metrics_ms": {name: {
                "count": len(values := [row["metrics_ms"][name] for row in valid if name in row["metrics_ms"]]),
                "p50": percentile(values, 50), "p95": percentile(values, 95),
            } for name in names},
            "samples": rows,
        }
    return {"schema_version": 1, "groups": result,
            "boundary": "App TextWatcher -> current valid result about-to-draw / swap-chain commit; neither is physical display time.",
            "incomplete_policy": "Incomplete attempts retained; their latency is censored, never zero or silently dropped from attempt counts."}


def compare(baseline: dict, candidate: dict) -> dict:
    for field in ("package", "fingerprint", "sdk", "mode", "input_mode", "configuration", "cases", "warmup_rounds"):
        if baseline.get(field) != candidate.get(field):
            raise ValueError(f"Noncomparable reports: {field} differs")
    before, after = summarize(baseline), summarize(candidate)
    deltas = {}
    for case in sorted(set(before["groups"]) | set(after["groups"])):
        old, new = before["groups"].get(case), after["groups"].get(case)
        if old is None or new is None:
            raise ValueError("Missing matching case")
        values = {}
        for metric in sorted(set(old["metrics_ms"]) & set(new["metrics_ms"])):
            values[metric] = {f"{q}_candidate_minus_baseline": new["metrics_ms"][metric][q] - old["metrics_ms"][metric][q]
                              for q in ("p50", "p95")
                              if new["metrics_ms"][metric][q] is not None and old["metrics_ms"][metric][q] is not None}
        deltas[case] = {"baseline_attempted": old["attempted"], "candidate_attempted": new["attempted"],
                        "baseline_incomplete": old["incomplete"], "candidate_incomplete": new["incomplete"],
                        "deltas_ms": values}
    return {"baseline": before, "candidate": after, "comparison": deltas,
            "interpretation": "Negative deltas favor candidate only within this fixture/device/scenario. Check incomplete counts and raw samples; no significance or cross-device claim."}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--candidate-ref")
    parser.add_argument("--baseline-ref")
    parser.add_argument("--candidate-apk-sha256")
    parser.add_argument("--baseline-apk-sha256")
    args = parser.parse_args()
    candidate = json.loads(args.input.read_text(encoding="utf-8"))
    output = compare(json.loads(args.baseline.read_text(encoding="utf-8")), candidate) if args.baseline else summarize(candidate)
    output["provenance"] = {key: getattr(args, key) for key in
                            ("candidate_ref", "baseline_ref", "candidate_apk_sha256", "baseline_apk_sha256")}
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(args.out)


if __name__ == "__main__":
    main()
