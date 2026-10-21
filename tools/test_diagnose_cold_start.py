#!/usr/bin/env python3
"""No-ADB unit tests for per-launch stage correlation."""
import unittest
from diagnose_cold_start import parse_stages, stats


class StageParserTests(unittest.TestCase):
    def test_only_logs_after_matching_marker(self):
        lines = """I/OmniFlowStartup: stage=first_predraw elapsed_ms=999
I/OmniFlowBench: OF_START_mine
I/OmniFlowStartup: stage=on_create elapsed_ms=3
I/OmniFlowStartup: stage=first_predraw elapsed_ms=37
I/OmniFlowStartup: stage=first_frame_posted elapsed_ms=39
I/OmniFlowStartup: stage=rules_ready elapsed_ms=77
"""
        result = parse_stages(lines, "OF_START_mine")
        self.assertEqual(result["on_create"], 3)
        self.assertEqual(result["first_predraw"], 37)
        self.assertEqual(result["first_frame_posted"], 39)
        self.assertEqual(result["rules_ready"], 77)
        self.assertIsNone(result["rules_error"])

    def test_does_not_invent_missing_logs(self):
        result = parse_stages("I/OmniFlowStartup: stage=first_predraw elapsed_ms=8",
                              "OF_START_notthere")
        self.assertTrue(all(value is None for value in result.values()))

    def test_error_is_not_rules_ready(self):
        result = parse_stages(
            "I/OmniFlowBench: OF_START_case\n"
            "I/OmniFlowStartup: stage=rules_error elapsed_ms=150",
            "OF_START_case",
        )
        self.assertIsNone(result["rules_ready"])
        self.assertEqual(result["rules_error"], 150)

    def test_percentile_and_empty_data(self):
        self.assertEqual(stats([100, 200, 300, 400, 500])["median_ms"], 300)
        self.assertEqual(stats([])["count"], 0)
        self.assertIsNone(stats([])["median_ms"])


if __name__ == "__main__":
    unittest.main()
