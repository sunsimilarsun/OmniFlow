#!/usr/bin/env python3
"""Audit Android CI evidence from locally exported GitHub Actions JSON.

This is read-only: it does not call GitHub, run a build, or label an APK tested.
Export JSON with gh api repos/OWNER/REPO/actions/runs/RUN_ID/jobs and
gh api repos/OWNER/REPO/actions/runs/RUN_ID/artifacts.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import sys

BUILD_STEP = "Build installable debug APK"
UPLOAD_STEP = "Upload Debug APK"
ARTIFACT_PREFIX = "OmniFlow-v0.3.0-debug-apk-"


def audit(jobs_payload: dict, artifacts_payload: dict | None = None,
          *, expected_sha: str | None = None, job_name: str = "android") -> dict:
    """Classify observed steps independently of build and artifact assertions."""
    jobs = jobs_payload.get("jobs")
    if not isinstance(jobs, list):
        raise ValueError("jobs JSON must contain a jobs array")
    matches = [job for job in jobs if isinstance(job, dict) and job.get("name") == job_name]
    if len(matches) != 1:
        return {"status": "JOB_NOT_UNIQUE", "job": job_name, "matches": len(matches),
                "ci_artifact_verified": False}
    job = matches[0]
    result = {"job": job_name, "run_id": job.get("run_id"),
              "job_conclusion": job.get("conclusion"), "ci_artifact_verified": False}
    if job.get("status") != "completed":
        return {**result, "status": "JOB_NOT_COMPLETED"}
    steps = job.get("steps")
    if steps is None:
        return {**result, "status": "NO_STEP_EVIDENCE",
                "detail": "Job returned null/missing steps; inspect its step endpoint."}
    if not isinstance(steps, list):
        raise ValueError("job steps must be an array or null")
    if not steps:
        return {**result, "status": "PRE_STEP_FAILURE" if job.get("conclusion") == "failure"
                else "NO_STEP_EVIDENCE"}
    failed_step = next((s.get("name") for s in steps if isinstance(s, dict)
                        and s.get("conclusion") in ("failure", "timed_out", "cancelled")), None)
    if job.get("conclusion") != "success":
        return {**result, "status": "STEP_FAILURE" if failed_step else "JOB_FAILED_NO_FAILED_STEP",
                "first_failing_step": failed_step}

    def succeeded(name: str) -> bool:
        matches = [s for s in steps if isinstance(s, dict) and s.get("name") == name]
        return len(matches) == 1 and matches[0].get("status") == "completed" and matches[0].get("conclusion") == "success"

    if not succeeded(BUILD_STEP):
        return {**result, "status": "BUILD_NOT_VERIFIED"}
    if not succeeded(UPLOAD_STEP):
        return {**result, "status": "UPLOAD_NOT_VERIFIED"}
    if artifacts_payload is None or not expected_sha:
        return {**result, "status": "ARTIFACT_NOT_CHECKED"}
    artifacts = artifacts_payload.get("artifacts")
    if not isinstance(artifacts, list):
        raise ValueError("artifacts JSON must contain an artifacts array")
    candidates = [a for a in artifacts if isinstance(a, dict)
                  and isinstance(a.get("name"), str)
                  and a["name"].startswith(ARTIFACT_PREFIX)
                  and a.get("expired") is False
                  and isinstance(a.get("size_in_bytes"), int) and a["size_in_bytes"] > 0
                  and isinstance(a.get("workflow_run"), dict)
                  and a["workflow_run"].get("id") == job.get("run_id")
                  and a["workflow_run"].get("head_sha") == expected_sha]
    if len(candidates) != 1:
        return {**result, "status": "ARTIFACT_MISSING_OR_AMBIGUOUS",
                "matching_artifacts": len(candidates)}
    return {**result, "status": "CI_APK_ARTIFACT_VERIFIED",
            "ci_artifact_verified": True, "artifact_id": candidates[0].get("id"),
            "device_upgrade_verified": False, "room_migration_verified": False}


def load_json(path: Path) -> dict:
    """Accept UTF-8, UTF-8 BOM and PowerShell 5.1 UTF-16 redirection."""
    data = path.read_bytes()
    encoding = "utf-16" if data.startswith((bytes((255, 254)), bytes((254, 255)))) else "utf-8-sig"
    result = json.loads(data.decode(encoding))
    if not isinstance(result, dict):
        raise ValueError("GitHub export must contain a JSON object")
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jobs", type=Path, required=True, help="GitHub Actions jobs JSON export")
    parser.add_argument("--artifacts", type=Path, help="GitHub Actions artifacts JSON export")
    parser.add_argument("--expected-sha", help="Full commit SHA of the run being audited")
    parser.add_argument("--job", default="android", help="Job name (default: android)")
    args = parser.parse_args(argv)
    try:
        jobs = load_json(args.jobs)
        artifacts = load_json(args.artifacts) if args.artifacts else None
        report = audit(jobs, artifacts, expected_sha=args.expected_sha, job_name=args.job)
    except (OSError, UnicodeError, ValueError, TypeError) as exc:
        print("INVALID_CI_EVIDENCE: " + str(exc), file=sys.stderr)
        return 2
    print(json.dumps(report, ensure_ascii=False, sort_keys=True))
    return 0 if report["ci_artifact_verified"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
