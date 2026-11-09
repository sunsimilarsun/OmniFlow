#!/usr/bin/env python3
"""Run real Browser/committed Media codecs on the host JVM; never builds Android or mutates Media.

Evidence is production source compatibility and receipt interpretation only, not device IPC or playback.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--media-ref", default="28951cba6460e4336f92ef575e6caaf732618069")
    parser.add_argument("--jvm-jars", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    fixture = Path(__file__).resolve().parent
    media_sha = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
        args.media_ref + "^{commit}"], cwd=root, text=True, encoding="utf-8").strip()
    browser_head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True, encoding="utf-8").strip()
    output = args.output_dir or Path(tempfile.mkdtemp(prefix="browser-media-codecs-"))
    output.mkdir(parents=True, exist_ok=True)
    source = output / "sources"
    source.mkdir(exist_ok=True)
    evidence = {"scope": "Host JVM production codecs only; not Android build, install, IPC or playback",
        "media_sha": media_sha, "browser_head": browser_head, "sources": {}}

    def record(name: str, content: bytes, origin: str) -> None:
        (source / name).write_bytes(content)
        evidence["sources"][name] = {"origin": origin, "sha256": hashlib.sha256(content).hexdigest()}

    for path in ("apps/media/app/src/main/java/dev/omniflow/media/MediaHandoffContract.kt",
                 "native/android/MediaPortableJsonGuard.kt"):
        data = subprocess.check_output(["git", "show", media_sha + ":" + path], cwd=root)
        record(Path(path).name, data, media_sha + ":" + path)
    local_files = {
        "BrowserMediaHandoffContract.kt": root / "apps/browser/app/src/main/java/dev/omniflow/omniflow/BrowserMediaHandoffContract.kt",
        "BrowserMediaCodecInteropTest.kt": fixture / "BrowserMediaCodecInteropTest.kt",
        "browser-play-and-save.v1.json": fixture / "play-and-save.v1.json",
    }
    for name, path in local_files.items():
        record(name, path.read_bytes(), str(path.resolve()))
    jars = sorted(args.jvm_jars.glob("*.jar"))
    if not jars:
        raise SystemExit("--jvm-jars needs Kotlin compiler/stdlib, JUnit, Hamcrest and org.json jars")
    classpath = os.pathsep.join(str(path.resolve()) for path in jars)
    classes = output / "classes"
    classes.mkdir(exist_ok=True)
    compile_command = ["java", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(classes),
        *[str(path) for path in sorted(source.glob("*.kt"))]]
    compiled = subprocess.run(compile_command, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    (output / "compiler.log").write_text(compiled.stdout + compiled.stderr, encoding="utf-8")
    evidence["compile_command"] = compile_command
    evidence["compiler_exit"] = compiled.returncode
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        evidence["test_exit"] = None
        code = compiled.returncode
    else:
        test_command = ["java", "-Dfile.encoding=UTF-8", "-Dbrowser.fixture=" + str(source / "browser-play-and-save.v1.json"),
            "-cp", str(classes) + os.pathsep + classpath,
            "org.junit.runner.JUnitCore", "dev.omniflow.omniflow.BrowserMediaCodecInteropTest"]
        tested = subprocess.run(test_command, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
        (output / "junit.log").write_text(tested.stdout + tested.stderr, encoding="utf-8")
        evidence["test_command"] = test_command
        evidence["test_exit"] = tested.returncode
        print(tested.stdout + tested.stderr)
        code = tested.returncode
    (output / "evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Evidence:", output / "evidence.json")
    return code


if __name__ == "__main__":
    raise SystemExit(main())
