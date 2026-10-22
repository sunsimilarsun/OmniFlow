#!/usr/bin/env python3
"""Safely remove superseded OmniFlow APK workflow artifacts, never Release assets.

Dry-run by default. Use --apply to delete; requires GH_TOKEN/GITHUB_TOKEN with
Actions:write. Runs with Python stdlib, including on a local machine when hosted
GitHub runners are blocked by artifact quota.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from collections import defaultdict
from typing import Any

API = "https://api.github.com"


def api(method: str, path: str, token: str) -> Any:
    request = urllib.request.Request(
        API + path,
        headers={
            "Accept": "application/vnd.github+json",
            "Authorization": "Bearer " + token,
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "omniflow-artifact-cleanup/1.0",
        },
        method=method,
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as reply:
            return json.load(reply) if reply.status != 204 else None
    except urllib.error.HTTPError as exc:
        message = exc.read().decode("utf-8", "replace")[:450]
        raise RuntimeError(f"GitHub API {method} {path}: HTTP {exc.code}: {message}") from exc


def all_artifacts(repo: str, token: str) -> list[dict[str, Any]]:
    artifacts: list[dict[str, Any]] = []
    for page in range(1, 101):
        payload = api("GET", f"/repos/{repo}/actions/artifacts?per_page=100&page={page}", token)
        chunk = payload.get("artifacts", [])
        artifacts.extend(chunk)
        if len(chunk) < 100:
            return artifacts
    raise RuntimeError("Artifact listing exceeds 10,000 items; refuse partial cleanup")


def latest_successful_main(repo: str, token: str) -> int | None:
    payload = api("GET", f"/repos/{repo}/actions/runs?branch=main&status=success&per_page=1", token)
    runs = payload.get("workflow_runs", [])
    return int(runs[0]["id"]) if runs else None


def apk_kind(name: str) -> str | None:
    name = name.lower()
    if not name.startswith("omniflow-") or "apk" not in name:
        return None
    if "profile" in name:
        return "profile"
    if "debug" in name:
        return "debug"
    return None


def plan_cleanup(
    artifacts: list[dict[str, Any]],
    *,
    keep_per_kind: int,
    protected_runs: set[int],
    protected_ids: set[int],
    max_delete: int,
) -> tuple[list[dict[str, Any]], dict[str, int]]:
    grouped: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for artifact in artifacts:
        kind = apk_kind(str(artifact.get("name", "")))
        if kind and not artifact.get("expired"):
            grouped[kind].append(artifact)
    planned: list[dict[str, Any]] = []
    counts: dict[str, int] = {}
    for kind, group in grouped.items():
        group.sort(key=lambda a: (str(a.get("created_at", "")), int(a["id"])), reverse=True)
        counts[kind] = len(group)
        keep_ids = {int(a["id"]) for a in group[:keep_per_kind]}
        for artifact in group:
            artifact_id = int(artifact["id"])
            run_id = int((artifact.get("workflow_run") or {}).get("id") or 0)
            if artifact_id in keep_ids or artifact_id in protected_ids or run_id in protected_runs:
                continue
            planned.append(artifact)
    planned.sort(key=lambda a: (str(a.get("created_at", "")), int(a["id"])))
    return planned[:max_delete], counts


def gib(n: int) -> str:
    return f"{n / 1024**3:.2f} GiB"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default="sunsimilarsun/OmniFlow")
    parser.add_argument("--keep-per-kind", type=int, default=2)
    parser.add_argument("--keep-run", type=int, action="append", default=[])
    parser.add_argument("--keep-id", type=int, action="append", default=[])
    parser.add_argument("--max-delete", type=int, default=500)
    parser.add_argument("--apply", action="store_true", help="Perform irreversible deletion")
    args = parser.parse_args(argv)
    if args.keep_per_kind < 1 or args.max_delete < 1 or args.repo.count("/") != 1:
        parser.error("Invalid repository, --keep-per-kind or --max-delete")
    token = os.getenv("GH_TOKEN") or os.getenv("GITHUB_TOKEN")
    if not token:
        parser.error("Set GH_TOKEN or GITHUB_TOKEN (Actions read/write); token is not printed")

    artifacts = all_artifacts(args.repo, token)
    main_run = latest_successful_main(args.repo, token)
    protected_runs = set(args.keep_run)
    if main_run is not None:
        protected_runs.add(main_run)
    planned, counts = plan_cleanup(
        artifacts, keep_per_kind=args.keep_per_kind,
        protected_runs=protected_runs, protected_ids=set(args.keep_id),
        max_delete=args.max_delete,
    )
    estimated = sum(int(a.get("size_in_bytes", 0)) for a in planned)
    print(f"Repository {args.repo}; total listed artifacts: {len(artifacts)}")
    print(f"Eligible APK artifacts: {counts}; protected run IDs: {sorted(protected_runs)}")
    print(f"{'DELETE' if args.apply else 'DRY RUN'}: {len(planned)} candidates; {gib(estimated)} estimated savings")
    for a in planned[:20]:
        print(f"  {a['id']} {a['name']} {gib(int(a.get('size_in_bytes', 0)))} {a.get('created_at', '')}")
    if len(planned) > 20:
        print(f"  ... and {len(planned) - 20} more")
    if not args.apply:
        print("Nothing deleted; review candidates, then run with --apply.")
        return 0

    deleted = 0
    reclaimed = 0
    for a in planned:
        artifact_id = int(a["id"])
        try:
            api("DELETE", f"/repos/{args.repo}/actions/artifacts/{artifact_id}", token)
        except RuntimeError as exc:
            print(f"STOP on {artifact_id}: {exc}", file=sys.stderr)
            print(f"Already deleted {deleted}; {gib(reclaimed)}")
            return 1
        deleted += 1
        reclaimed += int(a.get("size_in_bytes", 0))
    print(f"Deleted {deleted} artifacts, freeing approximately {gib(reclaimed)} of current storage.")
    print("Billing usage dashboard may take 6–12 hours to reflect the change.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
