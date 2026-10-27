"""R2 CI audit tests: no network, SDK, Flutter or credentials required."""
from pathlib import Path
import json
import subprocess
import sys
import tempfile
import unittest

import r2_ci_evidence as audit_tool

SHA = "a" * 40
RUN_ID = 1234


def step(name, conclusion="success"):
    return {"name": name, "status": "completed", "conclusion": conclusion}


def jobs(*, conclusion="success", steps=None, status="completed"):
    if steps is None:
        steps = [step(audit_tool.BUILD_STEP), step(audit_tool.UPLOAD_STEP)]
    return {"jobs": [{"name": "android", "run_id": RUN_ID, "status": status,
                      "conclusion": conclusion, "steps": steps}]}


def artifacts(*, sha=SHA, run_id=RUN_ID, expired=False, size=128):
    return {"artifacts": [{"id": 234, "name": audit_tool.ARTIFACT_PREFIX + "1-1",
                           "expired": expired, "size_in_bytes": size,
                           "workflow_run": {"id": run_id, "head_sha": sha}}]}


class AuditTests(unittest.TestCase):
    def test_pre_step_failure_never_misclassified_as_compilation(self):
        report = audit_tool.audit(jobs(conclusion="failure", steps=[]))
        self.assertEqual(report["status"], "PRE_STEP_FAILURE")
        self.assertFalse(report["ci_artifact_verified"])

    def test_null_steps_require_separate_evidence(self):
        payload = jobs(conclusion="failure")
        payload["jobs"][0]["steps"] = None
        self.assertEqual(audit_tool.audit(payload)["status"], "NO_STEP_EVIDENCE")

    def test_first_failing_real_step_is_exposed(self):
        report = audit_tool.audit(jobs(conclusion="failure", steps=[step("Analyze", "failure")]))
        self.assertEqual(report["status"], "STEP_FAILURE")
        self.assertEqual(report["first_failing_step"], "Analyze")

    def test_artifact_without_successful_build_is_insufficient(self):
        report = audit_tool.audit(jobs(steps=[step(audit_tool.BUILD_STEP, "failure"),
                                              step(audit_tool.UPLOAD_STEP)]),
                                  artifacts(), expected_sha=SHA)
        self.assertEqual(report["status"], "BUILD_NOT_VERIFIED")

    def test_success_without_artifact_evidence_is_not_delivered(self):
        self.assertEqual(audit_tool.audit(jobs())["status"], "ARTIFACT_NOT_CHECKED")
        self.assertEqual(audit_tool.audit(jobs(), {"artifacts": []}, expected_sha=SHA)["status"],
                         "ARTIFACT_MISSING_OR_AMBIGUOUS")

    def test_artifact_must_match_run_sha_and_not_expire(self):
        for kwargs in ({"sha": "b" * 40}, {"run_id": 9999},
                       {"expired": True}, {"size": 0}):
            with self.subTest(kwargs=kwargs):
                report = audit_tool.audit(jobs(), artifacts(**kwargs), expected_sha=SHA)
                self.assertFalse(report["ci_artifact_verified"])

    def test_verified_ci_upload_never_claims_room_or_device(self):
        report = audit_tool.audit(jobs(), artifacts(), expected_sha=SHA)
        self.assertEqual(report["status"], "CI_APK_ARTIFACT_VERIFIED")
        self.assertTrue(report["ci_artifact_verified"])
        self.assertFalse(report["device_upgrade_verified"])
        self.assertFalse(report["room_migration_verified"])

    def test_missing_and_ambiguous_jobs_refuse(self):
        self.assertEqual(audit_tool.audit({"jobs": []})["status"], "JOB_NOT_UNIQUE")
        same = jobs()
        same["jobs"].append(same["jobs"][0].copy())
        self.assertEqual(audit_tool.audit(same)["matches"], 2)

    def test_invalid_payload_rejected(self):
        with self.assertRaises(ValueError):
            audit_tool.audit({"status": "success"})
        with self.assertRaises(ValueError):
            audit_tool.audit(jobs(), {"artifacts": "not a list"}, expected_sha=SHA)

    def test_cli_accepts_powershell_and_utf8_bom_exports(self):
        with tempfile.TemporaryDirectory() as directory:
            jpath = Path(directory) / "jobs.json"
            apath = Path(directory) / "artifacts.json"
            script = Path(audit_tool.__file__)
            cmd = [sys.executable, str(script), "--jobs", str(jpath),
                   "--artifacts", str(apath), "--expected-sha", SHA]
            for encoding in ("utf-16", "utf-8-sig"):
                with self.subTest(encoding=encoding):
                    jpath.write_text(json.dumps(jobs()), encoding=encoding)
                    apath.write_text(json.dumps(artifacts()), encoding=encoding)
                    result = subprocess.run(cmd, capture_output=True, text=True)
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertTrue(json.loads(result.stdout)["ci_artifact_verified"])

    def test_cli_nonzero_when_no_steps_and_zero_when_evidence_complete(self):
        with tempfile.TemporaryDirectory() as directory:
            jpath = Path(directory) / "jobs.json"
            apath = Path(directory) / "artifacts.json"
            jpath.write_text(json.dumps(jobs(conclusion="failure", steps=[])), encoding="utf-8")
            apath.write_text(json.dumps(artifacts()), encoding="utf-8")
            script = Path(audit_tool.__file__)
            cmd = [sys.executable, str(script), "--jobs", str(jpath),
                   "--artifacts", str(apath), "--expected-sha", SHA]
            first = subprocess.run(cmd, capture_output=True, text=True)
            self.assertEqual(first.returncode, 1, first.stderr)
            self.assertEqual(json.loads(first.stdout)["status"], "PRE_STEP_FAILURE")
            jpath.write_text(json.dumps(jobs()), encoding="utf-8")
            second = subprocess.run(cmd, capture_output=True, text=True)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertTrue(json.loads(second.stdout)["ci_artifact_verified"])


if __name__ == "__main__":
    unittest.main()
