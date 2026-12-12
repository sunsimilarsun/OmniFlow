#!/usr/bin/env python3
"""Regenerate the small, synthetic Browser media corpus using a local FFmpeg.

No copyrighted input, remote download, Android build, installation, or CI is used.
The committed files let HTTP and Kotlin tests run without requiring FFmpeg.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import shutil
import subprocess


def generate(destination: Path, ffmpeg: str) -> None:
    destination.mkdir(parents=True, exist_ok=True)
    common = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y"]

    def run(arguments: list[str]) -> None:
        subprocess.run(common + arguments, check=True, timeout=60)

    def video(size: str) -> list[str]:
        return ["-f", "lavfi", "-i", f"testsrc2=size={size}:rate=10", "-t", "2",
                "-an", "-c:v", "libx264", "-profile:v", "baseline", "-level", "3.0",
                "-pix_fmt", "yuv420p", "-preset", "veryfast", "-g", "10", "-keyint_min", "10",
                "-sc_threshold", "0", "-threads", "1"]

    run(video("320x180") + ["-movflags", "+faststart", str(destination / "sample.mp4")])
    run(["-f", "lavfi", "-i", "sine=frequency=440:sample_rate=22050", "-t", "1",
         "-c:a", "pcm_s16le", str(destination / "sample.wav")])
    for label, size in (("low", "160x90"), ("high", "320x180")):
        folder = destination / "hls" / label
        folder.mkdir(parents=True, exist_ok=True)
        run(video(size) + ["-hls_time", "1", "-hls_playlist_type", "vod",
                          "-hls_segment_filename", str(folder / "segment-%02d.ts"),
                          str(folder / "index.m3u8")])
    (destination / "hls" / "master.m3u8").write_text(
        "#EXTM3U\n#EXT-X-VERSION:3\n"
        '#EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=160x90,CODECS="avc1.42c01e"\n'
        "low/index.m3u8?variant=low\n"
        '#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180,CODECS="avc1.42c01e"\n'
        "high/index.m3u8?variant=high\n", encoding="utf-8")
    dash = destination / "dash"
    dash.mkdir(parents=True, exist_ok=True)
    run(video("320x180") + ["-f", "dash", "-seg_duration", "1", "-use_template", "1",
                             "-use_timeline", "1", str(dash / "manifest.mpd")])
    manifest = (dash / "manifest.mpd").read_text(encoding="utf-8")
    protected = manifest.replace('<Representation ',
        '<ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>\n'
        '\t\t\t<Representation ', 1)
    (dash / "protected.mpd").write_text(protected, encoding="utf-8")
    (destination / "hls" / "protected.m3u8").write_text(
        '#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n'
        '#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://fixture-protected",KEYFORMAT="com.apple.streamingkeydelivery"\n'
        '#EXTINF:1.0,\nhigh/segment-00.ts\n#EXT-X-ENDLIST\n', encoding="utf-8")
    print(f"Generated {len(list(destination.rglob('*.*')))} fixture files in {destination}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1] / "fixtures")
    args = parser.parse_args()
    executable = shutil.which(args.ffmpeg)
    if not executable:
        parser.error("FFmpeg is unavailable; use the committed corpus or install a local FFmpeg.")
    generate(args.output, executable)


if __name__ == "__main__":
    main()
