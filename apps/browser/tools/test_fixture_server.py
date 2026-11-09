"""Executed HTTP-service checks. They do not claim Android/WebView acceptance."""
from __future__ import annotations

import http.client
import json
from pathlib import Path
import re
import unittest
from urllib.parse import urljoin, urlsplit
from xml.etree import ElementTree

from fixture_server import FIXTURES, FixtureCluster


class FixtureServiceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cluster = FixtureCluster().__enter__()
        cls.origin = cls.cluster.primary.origin

    @classmethod
    def tearDownClass(cls) -> None:
        cls.cluster.__exit__()

    def request(self, path: str, method: str = "GET", headers: dict | None = None,
                origin: str | None = None) -> tuple[int, dict[str, str], bytes]:
        target = urlsplit(origin or self.origin)
        connection = http.client.HTTPConnection(target.hostname, target.port, timeout=4)
        try:
            connection.request(method, path, headers=headers or {})
            response = connection.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            connection.close()

    def test_synthetic_mp4_has_ftyp_and_real_range(self) -> None:
        status, headers, data = self.request("/media/sample.mp4", headers={"Range": "bytes=0-63"})
        self.assertEqual(206, status)
        self.assertEqual(64, len(data))
        self.assertEqual(b"ftyp", data[4:8])
        self.assertEqual("video/mp4", headers["Content-Type"])
        self.assertRegex(headers["Content-Range"], r"bytes 0-63/\d+")

    def test_extensionless_mime_and_head(self) -> None:
        status, headers, data = self.request("/media/no-extension?account=a&signature=fixture", "HEAD")
        self.assertEqual(200, status)
        self.assertEqual(b"", data)
        self.assertEqual("video/mp4", headers["Content-Type"])
        self.assertGreater(int(headers["Content-Length"]), 1000)

    def test_head_unavailable_get_still_works(self) -> None:
        self.assertEqual(405, self.request("/head-405.mp4", "HEAD")[0])
        self.assertEqual(206, self.request("/head-405.mp4", headers={"Range": "bytes=0-31"})[0])

    def test_hls_master_variants_relative_segments(self) -> None:
        status, headers, data = self.request("/hls/master.m3u8")
        self.assertEqual(200, status)
        text = data.decode()
        self.assertIn("RESOLUTION=160x90", text)
        self.assertIn("RESOLUTION=320x180", text)
        paths = [line for line in text.splitlines() if line and not line.startswith("#")]
        self.assertEqual(2, len(paths))
        for relative in paths:
            media_url = urljoin(self.origin + "/hls/master.m3u8", relative)
            target = urlsplit(media_url)
            status, _, playlist = self.request(target.path + "?" + target.query)
            self.assertEqual(200, status)
            segments = [line for line in playlist.decode().splitlines() if line and not line.startswith("#")]
            self.assertEqual(2, len(segments))
            for segment in segments:
                status, _, content = self.request(urlsplit(urljoin(media_url, segment)).path)
                self.assertEqual(200, status)
                self.assertEqual(0x47, content[0])  # Real MPEG transport stream sync byte.

    def test_dash_real_fragments_and_protection_marker(self) -> None:
        status, headers, data = self.request("/dash/manifest.mpd")
        self.assertEqual(200, status)
        self.assertEqual("application/dash+xml", headers["Content-Type"])
        root = ElementTree.fromstring(data)
        self.assertTrue(root.tag.endswith("MPD"))
        self.assertIn(b"SegmentTemplate", data)
        for name in ("init-stream0.m4s", "chunk-stream0-00001.m4s", "chunk-stream0-00002.m4s"):
            self.assertGreater(len(self.request("/dash/" + name)[2]), 100)
        protected = self.request("/dash/protected.mpd")[2]
        ElementTree.fromstring(protected)
        self.assertIn(b"ContentProtection", protected)
        self.assertIn(b"SAMPLE-AES", self.request("/hls/protected.m3u8")[2])

    def test_redirects_and_failure_states(self) -> None:
        status, headers, _ = self.request("/redirect.mp4")
        self.assertEqual(302, status)
        self.assertEqual("/media/sample.mp4?token=fixture-public", headers["Location"])
        status, headers, _ = self.request("/cross-origin.mp4")
        self.assertEqual(302, status)
        self.assertNotEqual(urlsplit(self.origin).netloc, urlsplit(headers["Location"]).netloc)
        for path, expected in (("/forbidden.mp4", 403), ("/expired.mp4", 410), ("/missing.mp4", 404)):
            self.assertEqual(expected, self.request(path)[0])

    def test_headers_and_cookie_are_required(self) -> None:
        self.assertEqual(403, self.request("/headers.mp4")[0])
        self.assertEqual(200, self.request("/headers.mp4", headers={
            "User-Agent": "Fixture test", "Referer": self.origin + "/headers.html"})[0])
        self.assertEqual(403, self.request("/cookie.mp4")[0])
        self.assertEqual(200, self.request("/cookie.mp4", headers={"Cookie": "fixture_session=yes"})[0])
        self.assertIn("HttpOnly", self.request("/login.html")[1]["Set-Cookie"])

    def test_probe_stress_fixture_ignores_range(self) -> None:
        status, headers, content = self.request("/large.mp4", headers={"Range": "bytes=0-16"})
        self.assertEqual(200, status)
        self.assertEqual(4 * 1024 * 1024, len(content))

    def test_dynamic_iframe_blob_and_mse_pages(self) -> None:
        for path, needle in (("/dynamic.html", b"createElement('source')"),
                             ("/frames.html", self.cluster.peer.origin.encode()),
                             ("/blob.html", b"URL.createObjectURL"),
                             ("/mse.html", b"MediaSource"), ("/capabilities.html", b'type="file"'),
                             ("/navigation.html", b"session=first"), ("/burst.html", b"i<64")):
            status, _, content = self.request(path)
            self.assertEqual(200, status)
            self.assertIn(needle, content)

    def test_diagnostics_do_not_record_credentials_or_query(self) -> None:
        secret = "not-a-real-secret-sentinel"
        self.request("/media/sample.mp4?access_token=" + secret, "HEAD", {
            "Authorization": "Bearer " + secret, "Cookie": "private=" + secret})
        data = self.request("/stats")[2]
        self.assertNotIn(secret.encode(), data)
        self.assertNotIn(b"access_token", data)
        stats = json.loads(data)
        self.assertTrue(stats["/media/sample.mp4"]["cookieSeen"])
        self.assertTrue(stats["/media/sample.mp4"]["authorizationSeen"])
        self.request("/media/" + secret)
        self.assertNotIn(secret.encode(), self.request("/stats")[2])

    def test_path_traversal_rejected(self) -> None:
        self.assertEqual(404, self.request("/media/../../tools/fixture_server.py")[0])


if __name__ == "__main__":
    unittest.main(verbosity=2)
