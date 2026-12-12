#!/usr/bin/env python3
"""Controllable HTTP media origin. Records body bytes/ranges, never credentials.

Default bind is loopback; use adb reverse tcp:8765 tcp:8765. Query mode chooses
slow, ignore-range, force-416, unknown-length, disconnect, expired, missing,
redirect or changed. Redirect supports a same-server absolute target path via
?mode=redirect&target=/other/path. POST /__control may set persistent modes/version.
GET /__stats returns interval overlap; POST /__reset resets only measurements.
This measures the client actually connected to it, not an imagined cache hit.
"""
import argparse
from collections import defaultdict
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import mimetypes
from pathlib import Path
import re
import socket
import threading
import time
from urllib.parse import parse_qs, unquote, urlsplit


class Evidence:
    def __init__(self, log=None):
        self.lock = threading.Lock()
        self.events = []
        self.controls = {}
        self.log = log

    def record(self, event):
        with self.lock:
            self.events.append(event)
            if self.log:
                self.log.parent.mkdir(parents=True, exist_ok=True)
                with self.log.open("a", encoding="utf-8") as target:
                    target.write(json.dumps(event, ensure_ascii=False) + "\n")

    def summary(self):
        with self.lock:
            events = list(self.events)
        resources = defaultdict(lambda: {"requests": 0, "bodyBytes": 0, "intervals": [], "statuses": {}})
        for event in events:
            key = event["path"] + "@" + event.get("etag", "")
            row = resources[key]
            row["requests"] += 1
            row["bodyBytes"] += event["bytes"]
            status = str(event["status"])
            row["statuses"][status] = row["statuses"].get(status, 0) + 1
            if event["bytes"] and event["offset"] is not None and event["status"] in (200, 206):
                row["intervals"].append([event["offset"], event["offset"] + event["bytes"]])
        for row in resources.values():
            merged = []
            for start, end in sorted(row.pop("intervals")):
                if merged and start <= merged[-1][1]:
                    merged[-1][1] = max(merged[-1][1], end)
                else:
                    merged.append([start, end])
            row["uniqueBodyBytes"] = sum(end - start for start, end in merged)
            row["overlapBodyBytes"] = row["bodyBytes"] - row["uniqueBodyBytes"]
            row["coveredRangesExclusiveEnd"] = merged
        return {"requestCount": len(events), "bodyBytes": sum(e["bytes"] for e in events),
                "resources": dict(resources), "events": events}


class MediaServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, root, evidence=None):
        self.root = Path(root).resolve()
        self.evidence = evidence or Evidence()
        super().__init__(address, Handler)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass  # Default logger exposes raw queries; structured evidence does not.

    def reply_json(self, code, value):
        body = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        path = urlsplit(self.path).path
        length = int(self.headers.get("Content-Length", "0"))
        if length > 8192:
            self.reply_json(413, {"error": "INPUT_TOO_LARGE"})
            return
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
        except (ValueError, UnicodeError):
            self.reply_json(400, {"error": "INVALID_JSON"})
            return
        if path == "/__reset":
            with self.server.evidence.lock:
                self.server.evidence.events.clear()
            self.reply_json(200, {"reset": True})
        elif path == "/__control" and isinstance(body.get("path"), str):
            with self.server.evidence.lock:
                self.server.evidence.controls[body["path"]] = {
                    key: body[key] for key in ("mode", "version", "bytesPerSecond") if key in body}
            self.reply_json(200, {"updated": body["path"]})
        else:
            self.reply_json(404, {"error": "NOT_FOUND"})

    def do_HEAD(self):
        self.serve(head=True)

    def do_GET(self):
        if urlsplit(self.path).path == "/__stats":
            self.reply_json(200, self.server.evidence.summary())
        else:
            self.serve(head=False)

    def serve(self, head):
        started = time.monotonic()
        parsed = urlsplit(self.path)
        path = unquote(parsed.path)
        query = parse_qs(parsed.query)
        with self.server.evidence.lock:
            control = dict(self.server.evidence.controls.get(path, {}))
        mode = query.get("mode", [control.get("mode", "normal")])[0]
        version = int(control.get("version", 1))
        resource = (self.server.root / path.lstrip("/")).resolve()
        event = {"path": path, "method": "HEAD" if head else "GET", "range": self.headers.get("Range"),
                 "ifRange": self.headers.get("If-Range"), "status": 0, "offset": None,
                 "bytes": 0, "etag": "", "elapsedMs": 0}
        # Header values other than Range/If-Range and URI query strings never enter evidence.
        try:
            if resource != self.server.root and self.server.root not in resource.parents:
                self.empty(403, event)
                return
            if mode in ("expired", "missing") or not resource.is_file():
                self.empty(403 if mode == "expired" else 404, event)
                return
            if mode == "redirect":
                target = query.get("target", [path])[0]
                redirected = urlsplit(target)
                if (not target.startswith("/") or target.startswith("//") or
                        redirected.scheme or redirected.netloc or redirected.fragment or
                        any(ord(value) < 32 or ord(value) == 127 for value in target)):
                    self.empty(400, event)
                    return
                target_resource = (self.server.root / unquote(redirected.path).lstrip("/")).resolve()
                if target_resource != self.server.root and self.server.root not in target_resource.parents:
                    self.empty(403, event)
                    return
                if not target_resource.is_file():
                    self.empty(404, event)
                    return
                self.send_response(302)
                self.send_header("Location", target)
                self.send_header("Content-Length", "0")
                self.end_headers()
                event["status"] = 302
                return
            payload = resource.read_bytes()
            if version != 1 or mode == "changed":
                # Same length, different bytes and validator: catches unsafe resume append.
                payload = bytes(value ^ 1 for value in payload)
            etag = '"' + hashlib.sha256(payload).hexdigest()[:24] + '"'
            event["etag"] = etag
            total = len(payload)
            range_header = self.headers.get("Range")
            start, end, status = 0, total - 1, 200
            valid_if_range = self.headers.get("If-Range") in (None, etag, "Mon, 09 Nov 2026 00:00:00 GMT")
            if range_header and mode != "ignore-range" and valid_if_range:
                match = re.fullmatch(r"bytes=(\d*)-(\d*)", range_header)
                if not match or not any(match.groups()):
                    self.empty(416, event, {"Content-Range": f"bytes */{total}"})
                    return
                first, last = match.groups()
                if not first:
                    start = max(0, total - int(last))
                else:
                    start = int(first)
                    end = min(total - 1, int(last)) if last else total - 1
                if start >= total or end < start or mode == "force-416":
                    self.empty(416, event, {"Content-Range": f"bytes */{total}"})
                    return
                status = 206
            elif mode == "force-416":
                self.empty(416, event, {"Content-Range": f"bytes */{total}"})
                return
            event.update(status=status, offset=start)
            body = memoryview(payload)[start:end + 1]
            self.send_response(status)
            mime = {".m3u8": "application/vnd.apple.mpegurl", ".mpd": "application/dash+xml",
                    ".m4s": "video/iso.segment"}.get(resource.suffix, mimetypes.guess_type(resource.name)[0] or "application/octet-stream")
            self.send_header("Content-Type", mime)
            self.send_header("ETag", etag)
            self.send_header("Last-Modified", "Mon, 09 Nov 2026 00:00:00 GMT")
            self.send_header("Accept-Ranges", "none" if mode == "ignore-range" else "bytes")
            if status == 206:
                self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
            if mode == "unknown-length":
                self.send_header("Connection", "close")
                self.close_connection = True
            else:
                self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            if head:
                return
            rate = int(control.get("bytesPerSecond", 128 * 1024 if mode == "slow" else 0))
            limit = min(len(body), 64 * 1024) if mode == "disconnect" else len(body)
            for offset in range(0, limit, 16 * 1024):
                block = body[offset:min(offset + 16 * 1024, limit)]
                self.wfile.write(block)
                self.wfile.flush()
                event["bytes"] += len(block)
                if rate:
                    time.sleep(len(block) / rate)
            if mode == "disconnect":
                self.close_connection = True
                self.connection.shutdown(socket.SHUT_RDWR)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            event["clientDisconnected"] = True
        finally:
            event["elapsedMs"] = round((time.monotonic() - started) * 1000, 2)
            self.server.evidence.record(event)

    def empty(self, status, event, headers=None):
        event["status"] = status
        self.send_response(status)
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.send_header("Content-Length", "0")
        self.end_headers()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--log", type=Path)
    args = parser.parse_args()
    server = MediaServer((args.bind, args.port), args.root, Evidence(args.log))
    print(f"Media fixture origin http://{args.bind}:{server.server_port}; adb reverse tcp:{server.server_port} tcp:{server.server_port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
