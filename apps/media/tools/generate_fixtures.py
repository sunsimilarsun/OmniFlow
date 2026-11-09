#!/usr/bin/env python3
"""Generate synthetic, redistributable MP4/HLS/DASH fixtures with local ffmpeg."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def generate(output: Path, ffmpeg: str = "ffmpeg", seconds: int = 24):
    output = output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    (output / "media").mkdir(exist_ok=True)

    def run(*args):
        # Some Windows ffmpeg builds resolve muxer-created init/segment files
        # against the working directory, even when the manifest path is absolute.
        subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *args],
                       cwd=Path(args[-1]).parent, check=True)

    head = output / "media/head.mp4"
    run("-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24", "-f", "lavfi", "-i",
        "sine=frequency=440:sample_rate=48000", "-t", str(seconds), "-c:v", "libx264",
        "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48", "-keyint_min", "48",
        "-sc_threshold", "0", "-b:v", "900k", "-c:a", "aac", "-b:a", "96k",
        "-movflags", "+faststart", str(head))
    run("-i", str(head), "-map", "0", "-c", "copy", str(output / "media/tail.mp4"))
    for name, width, rate in [("low", 320, "300k"), ("high", 640, "900k")]:
        folder = output / "hls" / name
        folder.mkdir(parents=True, exist_ok=True)
        run("-i", str(head), "-an", "-vf", f"scale={width}:-2", "-c:v", "libx264",
            "-preset", "ultrafast", "-g", "48", "-sc_threshold", "0", "-b:v", rate,
            "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", "-hls_playlist_type", "vod",
            "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4",
            "-hls_segment_filename", str(folder / "seg_%03d.m4s"), str(folder / "index.m3u8"))
    for name, frequency in [("en", 440), ("zh", 660)]:
        folder = output / "hls/audio" / name
        folder.mkdir(parents=True, exist_ok=True)
        run("-f", "lavfi", "-i", f"sine=frequency={frequency}:sample_rate=48000",
            "-t", str(seconds), "-c:a", "aac", "-b:a", "96k", "-f", "hls",
            "-hls_time", "2", "-hls_list_size", "0", "-hls_playlist_type", "vod",
            "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4",
            "-hls_segment_filename", str(folder / "seg_%03d.m4s"), str(folder / "index.m3u8"))
    master = '''#EXTM3U
#EXT-X-VERSION:7
#EXT-X-INDEPENDENT-SEGMENTS
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en/index.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="中文",LANGUAGE="zh",DEFAULT=NO,AUTOSELECT=YES,URI="audio/zh/index.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=450000,RESOLUTION=320x180,CODECS="avc1.42c00d,mp4a.40.2",AUDIO="aud"
low/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1100000,RESOLUTION=640x360,CODECS="avc1.42c01e,mp4a.40.2",AUDIO="aud"
high/index.m3u8
'''
    (output / "hls/master.m3u8").write_text(master, encoding="utf-8")
    vod = (output / "hls/low/index.m3u8").read_text(encoding="utf-8")
    (output / "hls/low/live.m3u8").write_text(vod.replace("#EXT-X-ENDLIST\n", "").replace("#EXT-X-PLAYLIST-TYPE:VOD\n", ""), encoding="utf-8")
    dash = output / "dash"
    dash.mkdir(exist_ok=True)
    run("-i", str(head), "-map", "0:v:0", "-map", "0:a:0", "-c", "copy", "-f", "dash",
        "-seg_duration", "2", "-use_template", "1", "-use_timeline", "1", str(dash / "manifest.mpd"))
    (output / "edge").mkdir(exist_ok=True)
    (output / "edge/version.bin").write_bytes(bytes(range(256)) * 8192)
    manifest = {str(p.relative_to(output)): {"bytes": p.stat().st_size,
                "sha256": hashlib.sha256(p.read_bytes()).hexdigest()}
                for p in sorted(output.rglob("*")) if p.is_file() and p.name != "fixtures.json"}
    (output / "fixtures.json").write_text(json.dumps({"durationSeconds": seconds, "files": manifest}, indent=2) + "\n", encoding="utf-8")
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--seconds", type=int, default=24)
    args = parser.parse_args()
    files = generate(args.output, args.ffmpeg, args.seconds)
    print(json.dumps({"files": len(files), "totalBytes": sum(f["bytes"] for f in files.values())}))
