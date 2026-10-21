#!/usr/bin/env python3
"""Parser/summarizer regression tests; do not require Android or adb."""
import unittest
from benchmark_router_startup import parse_start, summarize


class StartupParserTests(unittest.TestCase):
    def test_cold_start(self):
        result = parse_start(
            "Starting: Intent { cmp=dev.omniflow.omniflow/.RouterEntryActivity }\n"
            "Status: ok\nLaunchState: COLD\nActivity: dev.omniflow.omniflow/.RouterEntryActivity\n"
            "ThisTime: 421\nTotalTime: 453\nWaitTime: 467\nComplete\n"
        )
        self.assertEqual(result["TotalTime"], 453)
        self.assertEqual(result["ThisTime"], 421)

    def test_hot_start_can_omit_this_time(self):
        result = parse_start("Status: ok\nTotalTime: 0\nWaitTime: 18\nComplete\n")
        self.assertIsNone(result["ThisTime"])
        self.assertEqual(result["TotalTime"], 0)

    def test_failed_start_rejected(self):
        with self.assertRaises(ValueError):
            parse_start("Status: timeout\nTotalTime: 9999\n")

    def test_missing_timings_rejected(self):
        with self.assertRaises(ValueError):
            parse_start("Status: ok\nComplete\n")

    def test_summary(self):
        rows = [
            {"mode": mode, "total_ms": value}
            for mode, values in (
                ("cold", [100, 300, 200]),
                ("warm", [25, 50]),
                ("hot", [0, 5]),
            )
            for value in values
        ]
        stats = summarize(rows)
        self.assertEqual(stats["cold"]["median_total_ms"], 200)
        self.assertEqual(stats["warm"]["median_total_ms"], 37.5)
        self.assertEqual(stats["hot"]["count"], 2)


if __name__ == "__main__":
    unittest.main()
