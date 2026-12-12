import http.client
import json
from pathlib import Path
import tempfile
import threading
import unittest

from fixture_server import Evidence, MediaServer


class FixtureServerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        root = Path(self.temp.name)
        (root / "media").mkdir()
        self.data = bytes(range(256)) * 1024
        (root / "media/test.mp4").write_bytes(self.data)
        self.server = MediaServer(("127.0.0.1", 0), root, Evidence())
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join()
        self.temp.cleanup()

    def request(self, path="/media/test.mp4", headers=None, method="GET", body=None):
        client = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=3)
        client.request(method, path, body=body, headers=headers or {})
        response = client.getresponse()
        try:
            data = response.read()
            return response.status, dict(response.getheaders()), data
        finally:
            client.close()

    def test_range_and_416(self):
        status, headers, body = self.request(headers={"Range": "bytes=100-199"})
        self.assertEqual(status, 206)
        self.assertEqual(headers["Content-Range"], f"bytes 100-199/{len(self.data)}")
        self.assertEqual(body, self.data[100:200])
        self.assertEqual(self.request(headers={"Range": "bytes=999999-"})[0], 416)

    def test_ignored_range_is_200_whole_body(self):
        status, _, body = self.request("/media/test.mp4?mode=ignore-range", {"Range": "bytes=100-199"})
        self.assertEqual((status, len(body)), (200, len(self.data)))

    def test_version_change_resets_if_range(self):
        _, headers, _ = self.request(method="HEAD")
        self.request("/__control", method="POST", body=json.dumps({"path": "/media/test.mp4", "version": 2}))
        status, new_headers, body = self.request(headers={"Range": "bytes=100-199", "If-Range": headers["ETag"]})
        self.assertEqual(status, 200)
        self.assertNotEqual(headers["ETag"], new_headers["ETag"])
        self.assertEqual(len(body), len(self.data))
        self.assertNotEqual(body, self.data)

    def test_unknown_length_closes_cleanly(self):
        status, headers, body = self.request("/media/test.mp4?mode=unknown-length")
        self.assertEqual(status, 200)
        self.assertNotIn("Content-Length", headers)
        self.assertEqual(body, self.data)

    def test_truncated_body_is_detectable(self):
        with self.assertRaises(http.client.IncompleteRead):
            self.request("/media/test.mp4?mode=disconnect")

    def test_expiry_missing_and_redirect(self):
        self.assertEqual(self.request("/media/test.mp4?mode=expired")[0], 403)
        self.assertEqual(self.request("/media/test.mp4?mode=missing")[0], 404)
        status, headers, _ = self.request("/media/test.mp4?mode=redirect")
        self.assertEqual((status, headers["Location"]), (302, "/media/test.mp4"))

    def test_redirect_to_different_directory_stays_inside_fixture_origin(self):
        nested = Path(self.temp.name) / "hls/nested"
        nested.mkdir(parents=True)
        playlist = b"#EXTM3U\n#EXTINF:1,\nsegment.bin\n#EXT-X-ENDLIST\n"
        (nested / "index.m3u8").write_bytes(playlist)
        status, headers, body = self.request("/media/test.mp4?mode=redirect&target=/hls/nested/index.m3u8")
        self.assertEqual((status, headers["Location"], body), (302, "/hls/nested/index.m3u8", b""))
        self.assertEqual(self.request(headers["Location"])[2], playlist)
        for target in ("https://outside.example/list.m3u8", "//outside.example/list.m3u8",
                       "/hls/nested/index.m3u8%23fragment"):
            self.assertEqual(self.request("/media/test.mp4?mode=redirect&target=" + target)[0], 400)
        self.assertEqual(self.request("/media/test.mp4?mode=redirect&target=/../outside.bin")[0], 403)

    def test_overlap_accounting_and_redaction(self):
        self.request("/media/test.mp4?token=do-not-log", {"Range": "bytes=0-99", "Authorization": "Bearer do-not-log"})
        self.request(headers={"Range": "bytes=50-149"})
        # /__stats completes after prior request handlers have returned.
        raw = self.request("/__stats")[2]
        summary = json.loads(raw)
        row = next(iter(summary["resources"].values()))
        self.assertEqual((row["bodyBytes"], row["uniqueBodyBytes"], row["overlapBodyBytes"]), (200, 150, 50))
        self.assertNotIn(b"do-not-log", raw)

    def test_traversal_denied(self):
        self.assertEqual(self.request("/%2e%2e/other")[0], 403)


if __name__ == "__main__":
    unittest.main()
