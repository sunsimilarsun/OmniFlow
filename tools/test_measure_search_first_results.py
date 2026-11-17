import unittest
from measure_search_first_results import sample_metrics, summarize, compare


def event(stage, at, generation=1, start=1_000_000):
    return {"sample": "s", "generation": generation, "stage": stage, "at_ns": at,
            "input_at_ns": start, "query_length": 2}


def sample(events):
    return {"id": "s", "case": "english", "status": "ok", "events": events}


def report(events):
    return {"schema_version": 1, "package": "dev.omniflow.search.perftest",
            "fingerprint": "controlled-device", "sdk": 31, "mode": "warm",
            "input_mode": "replace", "configuration": {"apps": True},
            "cases": [{"name": "english", "query": "OmniFlow"}], "warmup_rounds": 2,
            "samples": [sample(events)]}


class FirstResultsMeasurementTest(unittest.TestCase):
    def test_real_icons_and_desired_results_are_separate_from_first_text(self):
        rows = [event("input", 1_000_000), event("first_result_draw", 2_000_000),
                event("desired_result_draw", 4_000_000), event("first_screen_icons_draw", 5_000_000)]
        metrics = sample_metrics(sample(rows))["metrics_ms"]
        self.assertEqual(metrics["input_to_first_result_draw_ms"], 1)
        self.assertEqual(metrics["input_to_desired_result_draw_ms"], 3)
        self.assertEqual(metrics["input_to_first_screen_icons_draw_ms"], 4)

    def test_late_icons_from_a_superseded_generation_are_not_counted(self):
        rows = [event("input", 1_000_000), event("first_result_draw", 2_000_000),
                event("superseded", 3_000_000), event("input", 3_500_000, 2),
                event("first_screen_icons_draw", 4_000_000)]
        measured = sample_metrics(sample(rows))
        self.assertEqual(measured["status"], "ok")
        self.assertNotIn("input_to_first_screen_icons_draw_ms", measured["metrics_ms"])

    def test_superseded_result_cannot_count_as_current(self):
        rows = [event("input", 1_000_000), event("superseded", 2_500_000),
                event("input", 3_000_000, 2), event("first_result_draw", 4_000_000)]
        metrics = sample_metrics(sample(rows))
        self.assertEqual(metrics["status"], "no_current_result")
        self.assertNotIn("input_to_first_result_draw_ms", metrics["metrics_ms"])

    def test_later_refresh_does_not_erase_already_valid_first_result(self):
        rows = [event("input", 1_000_000), event("first_result_draw", 2_000_000),
                event("superseded", 2_500_000), event("input", 3_000_000, 2)]
        metrics = sample_metrics(sample(rows))
        self.assertEqual("ok", metrics["status"])
        self.assertEqual(1.0, metrics["metrics_ms"]["input_to_first_result_draw_ms"])

    def test_refresh_preserves_original_input_and_queue_is_separate(self):
        rows = [event("input", 1_000_000), event("superseded", 2_000_000),
                event("input", 3_000_000, 2), event("query_enqueued", 4_000_000, 2),
                event("worker_start", 7_000_000, 2), event("first_result_draw", 11_000_000, 2)]
        metrics = sample_metrics(sample(rows))["metrics_ms"]
        self.assertEqual(10.0, metrics["input_to_first_result_draw_ms"])
        self.assertEqual(3.0, metrics["worker_queue_wait_ms"])

    def test_resetting_clock_on_refresh_is_rejected(self):
        rows = [event("input", 1_000_000), event("input", 5_000_000, 2, start=5_000_000)]
        with self.assertRaisesRegex(ValueError, "reset"):
            sample_metrics(sample(rows))

    def test_missing_commit_is_not_zero(self):
        result = summarize(report([event("input", 1_000_000), event("first_result_draw", 2_000_000)]))
        metrics = result["groups"]["english"]["metrics_ms"]
        self.assertNotIn("input_to_frame_commit_ms", metrics)
        self.assertEqual(1, metrics["input_to_first_result_draw_ms"]["count"])

    def test_incomplete_attempt_is_retained(self):
        raw = report([event("input", 1_000_000)])
        summary = summarize(raw)["groups"]["english"]
        self.assertEqual(1, summary["attempted"])
        self.assertEqual(1, summary["incomplete"])
        self.assertEqual({}, summary["metrics_ms"])

    def test_nonmatching_configuration_is_not_compared(self):
        before = report([event("input", 1_000_000), event("first_result_draw", 2_000_000)])
        after = report([event("input", 1_000_000), event("first_result_draw", 2_000_000)])
        after["configuration"]["apps"] = False
        with self.assertRaisesRegex(ValueError, "configuration"):
            compare(before, after)

    def test_commit_must_follow_draw(self):
        rows = [event("input", 1_000_000), event("first_result_draw", 4_000_000),
                event("frame_commit", 3_000_000)]
        with self.assertRaisesRegex(ValueError, "Nonmonotonic"):
            sample_metrics(sample(rows))

    def test_real_zero_interval_is_allowed_without_fabricating_missing_values(self):
        result = sample_metrics(sample([event("input", 1_000_000), event("first_result_draw", 1_000_000)]))
        self.assertEqual(0, result["metrics_ms"]["input_to_first_result_draw_ms"])


if __name__ == "__main__":
    unittest.main()
