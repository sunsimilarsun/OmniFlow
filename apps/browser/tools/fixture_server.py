#!/usr/bin/env python3
"""Local Browser acceptance corpus; starts two HTTP origins without external traffic.

Default: http://127.0.0.1:8765/. For an Android device use `adb reverse tcp:8765
tcp:8765` and `adb reverse tcp:8766 tcp:8766`. For LAN testing explicitly choose
--host 0.0.0.0 --public-host <your-LAN-IP>; no credentials should be used here.
Responses intentionally include redirects, range failures, protected-manifest
markers and inaccessible media. A successful fixture test is NOT APK/device QA.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import contextlib
import html
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import threading
import time
from urllib.parse import urlsplit

FIXTURES = Path(__file__).resolve().parents[1] / "fixtures"
MIME = {".mp4": "video/mp4", ".wav": "audio/wav", ".m3u8": "application/vnd.apple.mpegurl",
        ".mpd": "application/dash+xml", ".ts": "video/mp2t", ".m4s": "video/iso.segment"}


class FixtureServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address: tuple[str, int], public_host: str, fixtures: Path):
        super().__init__(address, FixtureHandler)
        self.fixtures = fixtures
        self.public_host = public_host
        self.peer_origin = ""
        self.stats_lock = threading.Lock()
        self.stats: dict[str, dict[str, int | bool]] = defaultdict(
            lambda: {"requests": 0, "get": 0, "head": 0, "bytesSent": 0,
                     "cookieSeen": False, "authorizationSeen": False})

    @property
    def origin(self) -> str:
        return f"http://{self.public_host}:{self.server_port}"

    def snapshot(self) -> dict:
        with self.stats_lock:
            return {path: dict(values) for path, values in self.stats.items()}


class FixtureHandler(BaseHTTPRequestHandler):
    server: FixtureServer
    protocol_version = "HTTP/1.1"

    def log_message(self, *_: object) -> None:
        # Request lines may contain signed URLs. Do not emit paths, query values,
        # cookies, Authorization, Referer, or error payloads to server logs.
        pass

    def do_HEAD(self) -> None:
        self._respond(head=True)

    def do_GET(self) -> None:
        self._respond(head=False)

    def _record(self, path: str) -> None:
        # Finite known paths only: the diagnostic endpoint never stores raw URLs.
        relative = path.removeprefix("/media/") if path.startswith("/media/") else path.lstrip("/")
        file = (self.server.fixtures / relative).resolve()
        is_fixture = self.server.fixtures.resolve() in file.parents and file.is_file()
        safe = path if path in KNOWN_PATHS or is_fixture or path == "/media/no-extension" else "/unknown"
        self.stat_path = safe
        with self.server.stats_lock:
            item = self.server.stats[safe]
            item["requests"] += 1
            item["head" if self.command == "HEAD" else "get"] += 1
            item["cookieSeen"] |= bool(self.headers.get("Cookie"))
            item["authorizationSeen"] |= bool(self.headers.get("Authorization"))

    def _send(self, body: bytes, content_type: str, head: bool, status: int = 200,
              headers: dict[str, str] | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if not head:
            try:
                for start in range(0, len(body), 4096):
                    self.wfile.write(body[start:start + 4096])
                    self.wfile.flush()
                    with self.server.stats_lock:
                        self.server.stats[self.stat_path]["bytesSent"] += min(4096, len(body) - start)
            except (BrokenPipeError, ConnectionResetError):
                pass
        self.close_connection = True

    def _media(self, file: Path, head: bool, ignore_range: bool = False) -> None:
        if not file.is_file() or self.server.fixtures.resolve() not in file.resolve().parents:
            self._send(b"Not found", "text/plain", head, 404)
            return
        data = file.read_bytes()
        content_type = MIME.get(file.suffix, "application/octet-stream")
        header = self.headers.get("Range", "")
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", header)
        if match and not ignore_range:
            start = int(match[1])
            end = min(int(match[2]) if match[2] else len(data) - 1, len(data) - 1)
            if start >= len(data) or end < start:
                self._send(b"", content_type, head, 416, {"Content-Range": f"bytes */{len(data)}"})
                return
            self._send(data[start:end + 1], content_type, head, 206,
                       {"Content-Range": f"bytes {start}-{end}/{len(data)}", "Accept-Ranges": "bytes"})
            return
        self._send(data, content_type, head, headers={"Accept-Ranges": "bytes"})

    def _respond(self, head: bool) -> None:
        path = urlsplit(self.path).path
        self._record(path)
        if path == "/stats":
            self._send(json.dumps(self.server.snapshot(), sort_keys=True).encode(), "application/json", head)
            return
        if path == "/redirect.mp4":
            self._send(b"", "text/plain", head, 302, {"Location": "/media/sample.mp4?token=fixture-public"})
            return
        if path == "/cross-origin.mp4":
            self._send(b"", "text/plain", head, 302, {"Location": self.server.peer_origin + "/media/sample.mp4"})
            return
        if path == "/loop.mp4":
            self._send(b"", "text/plain", head, 302, {"Location": "/loop.mp4"})
            return
        if path in ("/forbidden.mp4", "/expired.mp4", "/missing.mp4"):
            self._send(b"fixture unavailable", "text/plain", head,
                       {"/forbidden.mp4": 403, "/expired.mp4": 410, "/missing.mp4": 404}[path])
            return
        if path == "/head-405.mp4" and head:
            self._send(b"", "text/plain", head, 405, {"Allow": "GET"})
            return
        if path == "/cookie.mp4" and "fixture_session=yes" not in self.headers.get("Cookie", "").split("; "):
            self._send(b"Fixture login required", "text/plain", head, 403)
            return
        if path == "/headers.mp4":
            ref = urlsplit(self.headers.get("Referer", ""))
            expected = urlsplit(self.server.origin)
            if not self.headers.get("User-Agent") or (ref.scheme, ref.netloc) != (expected.scheme, expected.netloc):
                self._send(b"Fixture UA and same-origin Referer required", "text/plain", head, 403)
                return
        if path == "/slow.mp4":
            time.sleep(2)
        if path == "/large.mp4":
            sample = (self.server.fixtures / "sample.mp4").read_bytes()
            self._send((sample * (4 * 1024 * 1024 // len(sample) + 1))[:4 * 1024 * 1024],
                       "video/mp4", head)  # Deliberately ignores Range.
            return
        if path in {"/head-405.mp4", "/headers.mp4", "/cookie.mp4", "/slow.mp4", "/media/no-extension"}:
            self._media(self.server.fixtures / "sample.mp4", head)
            return
        if path.startswith(("/hls/", "/dash/")):
            self._media(self.server.fixtures / path.lstrip("/"), head)
            return
        if path.startswith("/media/"):
            self._media(self.server.fixtures / path.removeprefix("/media/"), head)
            return
        page = page_content(path, self.server.origin, self.server.peer_origin)
        if page is not None:
            headers = {"Set-Cookie": "fixture_session=yes; Path=/; HttpOnly; SameSite=Lax"} if path == "/login.html" else {}
            self._send(page.encode("utf-8"), "text/html; charset=utf-8", head, headers=headers)
            return
        self._send(b"Not found", "text/plain", head, 404)


KNOWN_PATHS = {"/", "/stats", "/mp4.html", "/dynamic.html", "/frames.html", "/frame-media.html",
               "/blob.html", "/mse.html", "/headers.html", "/login.html", "/capabilities.html",
               "/burst.html", "/navigation.html", "/redirect.mp4", "/cross-origin.mp4", "/loop.mp4",
               "/forbidden.mp4", "/expired.mp4", "/missing.mp4", "/head-405.mp4", "/cookie.mp4",
               "/headers.mp4", "/slow.mp4", "/large.mp4"}


def page_content(path: str, origin: str, peer: str) -> str | None:
    pages = {
        "/": """<h1>OmniFlow Browser 本地验收</h1><p>合成媒体；设备表现须实际操作。测试接收器不代表真实 Media APK。</p>
        <ul>""" + "".join(f'<li><a href="{url}">{label}</a></li>' for url, label in (
            ("/mp4.html", "直链 MP4 / 无扩展 MIME / 音频"), ("/hls/master.m3u8", "HLS 主清单、多清晰度"),
            ("/dash/manifest.mpd", "DASH MPD"), ("/dash/protected.mpd", "受保护 MPD 标记（不含密钥）"),
            ("/hls/protected.m3u8", "受保护 HLS 标记（不含密钥）"),
            ("/dynamic.html", "动态 video/source"), ("/frames.html", "同源/跨源 iframe"),
            ("/blob.html", "blob 对象 URL 边界"), ("/mse.html", "真实 MSE / HTTP 分段边界"),
            ("/headers.html", "UA/Referer 依赖"), ("/login.html", "测试 Cookie 依赖"),
            ("/redirect.mp4", "302 同源"), ("/cross-origin.mp4", "302 跨源"),
            ("/forbidden.mp4", "403"), ("/expired.mp4", "410 过期"), ("/head-405.mp4", "HEAD405/GET 可用"),
            ("/large.mp4", "忽略 Range 的 4MiB 资源"), ("/loop.mp4", "循环重定向上限"),
            ("/slow.mp4", "2 秒延迟"), ("/burst.html", "分片/重复发现压力"),
            ("/navigation.html", "导航隔离"), ("/capabilities.html", "文件选择/站点权限/全屏"),
            ("/stats", "仅计数及凭据有无诊断"))) + "</ul>",
        "/mp4.html": '<h1>直接 MP4 / MIME</h1><video controls src="/media/sample.mp4"></video>'
                     '<video controls><source src="/media/no-extension" type="video/mp4"></video>'
                     '<audio controls src="/media/sample.wav"></audio>',
        "/dynamic.html": '''<h1>动态插入</h1><button onclick="insert()">插入并播放</button><div id="target"></div>
        <script>function insert(){const v=document.createElement('video');v.controls=true;
        const s=document.createElement('source');s.type='video/mp4';s.src='/media/no-extension?quality=dynamic';
        v.append(s);document.querySelector('#target').append(v);v.play().catch(()=>{});}</script>''',
        "/frame-media.html": '<video controls src="/media/sample.mp4?frame=true"></video>',
        "/frames.html": f'<h1>iframe 可观察范围</h1><p>同源 DOM 可检查；跨源 DOM 不可读，网络观察范围由 WebView 决定。</p>'
                        f'<iframe src="/frame-media.html"></iframe><iframe src="{html.escape(peer)}/frame-media.html"></iframe>',
        "/blob.html": '''<h1>blob URL 不是公网资源</h1><button onclick="play()">fetch 后用 blob 播放</button><video controls></video>
        <script>async function play(){const data=await(await fetch('/media/sample.mp4?blobInput=true')).blob();
        document.querySelector('video').src=URL.createObjectURL(data);document.querySelector('video').play().catch(()=>{});}</script>''',
        "/mse.html": '''<h1>MSE 有界示例</h1><p>仅观察到 m4s 不等于恢复完整播放源；MPD 是另一个候选。</p>
        <button onclick="play()">建立 MSE</button><video controls></video><pre id="result"></pre>
        <script>async function play(){const out=document.querySelector('#result');
        if(!window.MediaSource||!MediaSource.isTypeSupported('video/mp4; codecs="avc1.42c01e"')){out.textContent='此WebView不支持测试codec';return;}
        const ms=new MediaSource();const v=document.querySelector('video');v.src=URL.createObjectURL(ms);
        ms.addEventListener('sourceopen',async()=>{try{const sb=ms.addSourceBuffer('video/mp4; codecs="avc1.42c01e"');
        for(const part of ['/dash/init-stream0.m4s','/dash/chunk-stream0-00001.m4s','/dash/chunk-stream0-00002.m4s']){
        const bytes=await(await fetch(part)).arrayBuffer();await new Promise((resolve,reject)=>{sb.addEventListener('updateend',resolve,{once:true});sb.addEventListener('error',reject,{once:true});sb.appendBuffer(bytes);});}
        ms.endOfStream();v.play().catch(()=>{});out.textContent='MSE 已追加，是否播放以页面为准';}catch(e){out.textContent='MSE 当前不可用';}},{once:true});}</script>''',
        "/headers.html": '<h1>请求头依赖</h1><video controls src="/headers.mp4"></video>',
        "/login.html": '<h1>测试登录上下文</h1><p>本页设置了仅用于测试的 HttpOnly Cookie。默认探测/交接不得导出它。</p>'
                       '<video controls src="/cookie.mp4"></video>',
        "/burst.html": '''<h1>重复与分片压力</h1><button onclick="burst()">发出有限的64次请求</button>
        <script>async function burst(){for(let i=0;i<64;i++){await fetch('/hls/high/segment-0'+(i%2)+'.ts?part='+i);}
        for(let i=0;i<10;i++){const v=document.createElement('video');v.src='/media/sample.mp4?variant=identical';document.body.append(v);}}</script>''',
        "/navigation.html": '<h1>导航隔离</h1><video controls src="/media/sample.mp4?session=first"></video>'
                            '<p><a href="/dynamic.html">导航到新页面（旧候选应隔离）</a></p>',
        "/capabilities.html": '''<h1>WebView 能力</h1><input type="file" multiple accept="image/*,video/*">
        <video controls src="/media/sample.mp4"></video><button onclick="geo()">请求位置</button>
        <button onclick="camera()">请求摄像头</button><pre id="result"></pre><script>
        const out=document.querySelector('#result');function geo(){navigator.geolocation.getCurrentPosition(()=>out.textContent='位置已获批',()=>out.textContent='位置被拒绝或不可用');}
        async function camera(){try{const s=await navigator.mediaDevices.getUserMedia({video:true});out.textContent='相机已获批';s.getTracks().forEach(t=>t.stop());}catch(e){out.textContent='相机被拒绝或不可用（HTTP非安全上下文也会失败）';}}</script>''',
    }
    body = pages.get(path)
    if body is None:
        return None
    return ('<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
            '<title>OmniFlow Browser fixture</title><style>body{font:17px sans-serif;line-height:1.5;margin:20px;background:#f4f7fa;color:#182330}'
            'video,iframe{display:block;width:min(100%,480px);margin:16px 0}a{color:#164b9b}button{padding:10px;margin:8px}</style>'
            + body + '</html>')


class FixtureCluster:
    def __init__(self, host: str = "127.0.0.1", port: int = 0, peer_port: int = 0,
                 public_host: str = "127.0.0.1", fixtures: Path = FIXTURES):
        self.primary = FixtureServer((host, port), public_host, fixtures)
        try:
            self.peer = FixtureServer((host, peer_port), public_host, fixtures)
        except Exception:
            self.primary.server_close()
            raise
        self.primary.peer_origin = self.peer.origin
        self.peer.peer_origin = self.primary.origin
        self.threads: list[threading.Thread] = []

    def __enter__(self) -> "FixtureCluster":
        for server in (self.primary, self.peer):
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            self.threads.append(thread)
        return self

    def __exit__(self, *_: object) -> None:
        for server in (self.primary, self.peer):
            server.shutdown()
            server.server_close()
        for thread in self.threads:
            thread.join(timeout=2)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--public-host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--peer-port", type=int, default=8766)
    args = parser.parse_args()
    if not (FIXTURES / "sample.mp4").is_file():
        parser.error("Missing fixture corpus. Run generate_fixtures.py with local FFmpeg.")
    with FixtureCluster(args.host, args.port, args.peer_port, args.public_host) as cluster:
        print(json.dumps({"origin": cluster.primary.origin, "crossOrigin": cluster.peer.origin,
                          "deviceAcceptance": "NOT_RUN"}), flush=True)
        with contextlib.suppress(KeyboardInterrupt):
            threading.Event().wait()


if __name__ == "__main__":
    main()
