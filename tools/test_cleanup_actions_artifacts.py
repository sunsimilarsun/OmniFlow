"""Tests for dry-run retention policy; no GitHub credentials required."""
import importlib.util
from pathlib import Path
import unittest

source = Path(__file__).resolve().parents[1] / "tools" / "cleanup_actions_artifacts.py"
spec = importlib.util.spec_from_file_location("artifact_cleanup", source)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def artifact(i, name, created, run=100, expired=False):
    return {"id": i, "name": name, "created_at": created,
            "size_in_bytes": 100, "expired": expired, "workflow_run": {"id": run}}


class PlanTest(unittest.TestCase):
    def test_latest_two_protected_main_and_unrelated_data(self):
        items = [
            artifact(1, "OmniFlow-v0.3.0-debug-apk", "2026-10-01", 99),
            artifact(2, "OmniFlow-v0.3.0-debug-apk", "2026-10-02", 100),
            artifact(3, "OmniFlow-v0.3.0-debug-apk", "2026-10-03", 101),
            artifact(4, "OmniFlow-v0.3.0-debug-apk", "2026-10-04", 102),
            artifact(5, "Other-run-coverage", "2026-09-01", 1),
            artifact(6, "OmniFlow-profile-apk", "2026-10-02", 100),
            artifact(7, "OmniFlow-profile-apk", "2026-10-05", 103),
        ]
        planned, counts = module.plan_cleanup(
            items, keep_per_kind=2, protected_runs={99},
            protected_ids=set(), max_delete=30)
        self.assertEqual([item["id"] for item in planned], [2])
        self.assertEqual(counts, {"debug": 4, "profile": 2})

    def test_expired_unknown_and_custom_protect(self):
        items = [
            artifact(1, "OmniFlow-profile-apk", "2026-01-01", 1),
            artifact(2, "OmniFlow-profile-apk", "2026-01-02", 2),
            artifact(3, "OmniFlow-profile-apk", "2026-01-03", 3, expired=True),
            artifact(4, "coverage-report", "2026-01-01", 4),
        ]
        planned, _ = module.plan_cleanup(
            items, keep_per_kind=1, protected_runs=set(),
            protected_ids={1}, max_delete=30)
        self.assertEqual(planned, [])

    def test_delete_cap_and_oldest_first(self):
        items = [artifact(i, "OmniFlow-debug-apk", f"2026-10-{i:02d}", i) for i in range(1, 9)]
        planned, _ = module.plan_cleanup(
            items, keep_per_kind=2, protected_runs=set(),
            protected_ids=set(), max_delete=3)
        self.assertEqual([item["id"] for item in planned], [1, 2, 3])


if __name__ == "__main__":
    unittest.main()
