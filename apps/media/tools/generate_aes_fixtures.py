#!/usr/bin/env python3
"""Add synthetic AES-128 HLS fixtures to a directory made by generate_fixtures.py.

Requires local ffmpeg and the installed Python cryptography package. No media or
keys are downloaded. The fixed keys below belong only to these synthetic fixtures.

python generate_aes_fixtures.py --output <fixture-root> --ffmpeg <ffmpeg-executable>
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import subprocess

try:
    from cryptography.hazmat.primitives import padding
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
except ImportError as error:
    raise SystemExit("AES fixture generation requires the Python cryptography package.") from error


def encrypt(plain: bytes, key: bytes, iv: bytes) -> bytes:
    padder = padding.PKCS7(128).padder()
    padded = padder.update(plain) + padder.finalize()
    encryptor = Cipher(algorithms.AES(key), modes.CBC(iv)).encryptor()
    encrypted = encryptor.update(padded) + encryptor.finalize()
    # Generator sanity check uses the library implementation, never a custom AES primitive.
    decryptor = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
    restored = decryptor.update(encrypted) + decryptor.finalize()
    unpadder = padding.PKCS7(128).unpadder()
    assert unpadder.update(restored) + unpadder.finalize() == plain
    return encrypted


def generate_long(root: Path, source: Path, ffmpeg: str, key: bytes) -> dict:
    """300 real short GOPs, with long HTTP queries but short Windows file names."""
    clear, encrypted = root / "long-clear", root / "long"
    clear.mkdir(parents=True, exist_ok=True)
    encrypted.mkdir(parents=True, exist_ok=True)
    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
                    "-map", "0:v:0", "-map", "0:a:0", "-vf", "fps=25", "-c:v", "libx264",
                    "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "2", "-keyint_min", "2",
                    "-sc_threshold", "0", "-bf", "0", "-c:a", "copy", "-f", "hls",
                    "-hls_time", "0.08", "-hls_list_size", "0", "-hls_playlist_type", "vod",
                    "-hls_segment_type", "mpegts", "-hls_flags", "independent_segments",
                    "-start_number", "41", "-hls_segment_filename", str(clear / "seg_%05d.bin"),
                    str(clear / "index.m3u8")], cwd=clear, check=True)
    lines = (clear / "index.m3u8").read_text(encoding="utf-8").splitlines()
    sequence = int(next(line.split(":", 1)[1] for line in lines if line.startswith("#EXT-X-MEDIA-SEQUENCE:")))
    durations = [float(line.split(":", 1)[1].split(",", 1)[0]) for line in lines if line.startswith("#EXTINF:")]
    segments = [line for line in lines if line and not line.startswith("#")]
    if sequence != 41 or len(segments) < 291 or len(segments) != len(durations):
        raise ValueError("Long AES fixture must have at least 291 real segments starting at sequence 41.")
    # Sub-second HLS can make ffmpeg round TARGETDURATION to zero; use a valid positive ceiling.
    lines = [f"#EXT-X-TARGETDURATION:{max(1, math.ceil(max(durations)))}"
             if line.startswith("#EXT-X-TARGETDURATION:") else line for line in lines]
    query = "fixture_token=" + "synthetic-local-only-" * 9
    clear_http, encrypted_http, encrypted_local = [], [], []
    index = 0
    for line in lines:
        if not line or line.startswith("#"):
            clear_http.append(line)
            encrypted_http.append(line)
            encrypted_local.append(line)
            continue
        if index == 0:
            tag = '#EXT-X-KEY:METHOD=AES-128,URI="../keys/first.bin"'
            encrypted_http.append(tag)
            encrypted_local.append(tag)
        (encrypted / line).write_bytes(encrypt((clear / line).read_bytes(), key, (sequence + index).to_bytes(16, "big")))
        http_uri = f"{line}?{query}&part={sequence + index}"
        clear_http.append(http_uri)
        encrypted_http.append(http_uri)
        encrypted_local.append(line)
        index += 1
    clear_text, encrypted_text = "\n".join(clear_http) + "\n", "\n".join(encrypted_http) + "\n"
    (clear / "index.m3u8").write_text(clear_text, encoding="utf-8")
    (encrypted / "index.m3u8").write_text(encrypted_text, encoding="utf-8")
    # file:// has no HTTP query routing. These identical-byte local manifests let ffmpeg independently
    # decode all clear/encrypted segment files without starting a server or changing the HTTP fixtures.
    (clear / "index-local.m3u8").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (encrypted / "index-local.m3u8").write_text("\n".join(encrypted_local) + "\n", encoding="utf-8")
    size = (encrypted / "index.m3u8").stat().st_size
    if size <= 32768:
        raise ValueError("Long AES fixture must exceed the old 32 KiB manifest limit.")
    return {"segments": len(segments), "manifestBytes": size, "uniqueKeys": 1,
            "initialMediaSequence": sequence, "durationSeconds": round(sum(durations), 6),
            "videoFps": 25, "videoGopFrames": 2, "videoBFrames": 0,
            "clear": "hls-aes/long-clear/index.m3u8", "implicitIv": "hls-aes/long/index.m3u8",
            "localDecodeManifests": ["hls-aes/long-clear/index-local.m3u8", "hls-aes/long/index-local.m3u8"]}


def generate(output: Path, ffmpeg: str = "ffmpeg") -> dict:
    output = output.resolve()
    source = output / "media/head.mp4"
    if not source.is_file():
        raise ValueError("Run generate_fixtures.py first: media/head.mp4 is required.")
    root = output / "hls-aes"
    clear = root / "clear"
    clear.mkdir(parents=True, exist_ok=True)
    # Deliberately no .ts suffix: classification must come from the decrypted stream.
    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
                    "-map", "0:v:0", "-map", "0:a:0", "-c", "copy", "-f", "hls",
                    "-hls_time", "2", "-hls_list_size", "0", "-hls_playlist_type", "vod",
                    "-hls_segment_type", "mpegts", "-hls_flags", "independent_segments",
                    "-start_number", "41", "-hls_segment_filename", str(clear / "seg_%03d.bin"),
                    str(clear / "index.m3u8")], cwd=clear, check=True)
    lines = (clear / "index.m3u8").read_text(encoding="utf-8").splitlines()
    sequence = int(next(line.split(":", 1)[1] for line in lines if line.startswith("#EXT-X-MEDIA-SEQUENCE:")))
    assert sequence == 41
    segments = [line for line in lines if line and not line.startswith("#")]
    if len(segments) < 6:
        raise ValueError("At least six source segments are needed for rotation and clear transitions.")
    keys = root / "keys"
    keys.mkdir(exist_ok=True)
    first, second = bytes(range(1, 17)), bytes(range(128, 144))
    (keys / "first.bin").write_bytes(first)
    (keys / "second.bin").write_bytes(second)
    for mode in ["implicit", "mixed"]:
        folder = root / mode
        folder.mkdir(exist_ok=True)
        manifest = []
        index = 0
        for line in lines:
            if not line or line.startswith("#"):
                manifest.append(line)
                continue
            plain = (clear / line).read_bytes()
            if mode == "implicit":
                if index == 0:
                    manifest.append('#EXT-X-KEY:METHOD=AES-128,URI="../keys/first.bin"')
                payload = encrypt(plain, first, (sequence + index).to_bytes(16, "big"))
            elif index in (2, 5):
                manifest.append("#EXT-X-KEY:METHOD=NONE")
                payload = plain
            else:
                key_name, key = ("first", first) if index < 3 or index >= 6 else ("second", second)
                iv = (0x1000 + index).to_bytes(16, "big")
                manifest.append(f'#EXT-X-KEY:METHOD=AES-128,URI="../keys/{key_name}.bin",KEYFORMAT="identity",IV=0x{iv.hex()}')
                payload = encrypt(plain, key, iv)
            (folder / line).write_bytes(payload)
            manifest.append(line)
            index += 1
        (folder / "index.m3u8").write_text("\n".join(manifest) + "\n", encoding="utf-8")
    evidence = {
        "synthetic": True,
        "cipher": "AES-128-CBC/PKCS7",
        "initialMediaSequence": sequence,
        "segments": len(segments),
        "clear": "hls-aes/clear/index.m3u8",
        "implicitIv": "hls-aes/implicit/index.m3u8",
        "explicitIvRotationAndNone": "hls-aes/mixed/index.m3u8",
        "longVod": generate_long(root, source, ffmpeg, first),
    }
    (root / "fixtures.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
    inventory_file = output / "fixtures.json"
    inventory = json.loads(inventory_file.read_text(encoding="utf-8")) if inventory_file.exists() else {}
    inventory["files"] = {
        str(path.relative_to(output)): {"bytes": path.stat().st_size, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
        for path in sorted(output.rglob("*")) if path.is_file() and path != inventory_file
    }
    inventory["aes128"] = evidence
    inventory_file.write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")
    return evidence


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    print(json.dumps(generate(args.output, args.ffmpeg)))
