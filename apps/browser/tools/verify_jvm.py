#!/usr/bin/env python3
"""Run production pure-Kotlin logic and real loopback HTTP tests; never builds an Android APK."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

from fixture_server import FixtureCluster


PINNED_JARS = (
    "kotlin-compiler-embeddable-2.3.0.jar",
    "kotlin-stdlib-2.3.0.jar",
    "kotlin-script-runtime-2.3.0.jar",
    "kotlin-reflect-1.6.10.jar",
    "kotlin-daemon-embeddable-2.3.0.jar",
    "kotlinx-coroutines-core-jvm-1.8.0.jar",
    "annotations-13.0.jar",
    "junit-4.13.2.jar",
    "hamcrest-core-1.3.jar",
    "json-20260814.jar",
    "okhttp-jvm-5.4.0.jar",
    "mockwebserver-5.4.0.jar",
    "mockwebserver3-5.4.0.jar",
    "okio-jvm-3.17.0.jar",
)


def resolve_toolchain_jars(toolchain: Path) -> list[Path]:
    """Reject missing or extra JARs so stale versions cannot shadow pinned classes."""
    expected = set(PINNED_JARS)
    actual = {path.name for path in toolchain.glob("*.jar") if path.is_file()}
    missing, unexpected = sorted(expected - actual), sorted(actual - expected)
    if missing or unexpected:
        details = []
        if missing:
            details.append("missing: " + ", ".join(missing))
        if unexpected:
            details.append("unexpected (use a dedicated directory): " + ", ".join(unexpected))
        raise ValueError("Pinned JVM toolchain mismatch; " + "; ".join(details))
    return [toolchain / name for name in PINNED_JARS]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", required=True, type=Path, help="Directory of the pinned Kotlin/JUnit/JSON/OkHttp JARs")
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1] / "build/jvm-validation")
    args = parser.parse_args()
    app = Path(__file__).resolve().parents[1]
    repo = app.parents[1]
    source = app / "app/src/main/java/dev/omniflow/omniflow"
    tests = app / "app/src/test/java/dev/omniflow/omniflow"
    args.output.mkdir(parents=True, exist_ok=True)
    report = {"scope": "PURE_JVM_AND_HTTP_ONLY", "android_build": "NOT_RUN", "device_tests": "NOT_RUN", "steps": []}
    java = shutil.which("java")
    if not java:
        print("BLOCKED: JDK 17 or newer must be available on PATH.")
        return 2
    try:
        jars = resolve_toolchain_jars(args.toolchain)
    except ValueError as error:
        print(f"BLOCKED: {error}")
        return 2
    report["toolchain"] = [{"path": str(path.resolve()), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
                           for path in jars]
    cp = os.pathsep.join(str(p.resolve()) for p in jars)
    names = ["BrowserAbpRules", "BrowserAdBlockPolicy", "BrowserContentScripts", "BrowserUiState", "BrowserRecordCache",
             "BrowserSearchPolicy", "BrowserSitePolicy", "BrowserMediaHandoffContract", "BrowserMediaManifest", "BrowserBoundedDns",
             "MediaProbePolicy", "MediaProbeVerifier", "MediaRequestContext", "BrowserDynamicMediaSources", "MediaSniffer",
             "BrowserMediaAutoVerifier", "BrowserMediaPresentation", "BrowserMediaRouting",
             "BrowserMediaFrameSources", "BrowserMediaDocumentSnapshot",
             "BrowserTrialPlaybackContract", "BrowserPlaybackContext"]
    # Platform UI regressions run through Android Gradle/Robolectric, not this
    # deliberately pure-JVM compiler. Keep the boundary visible in the report.
    all_tests = sorted(tests.glob("*.kt"))
    android_tests = [p for p in all_tests if p.name == "BrowserIncomingPolicyTest.kt" or re.search(
        r"^import (?:android\.|androidx\.test\.|org\.robolectric\.)", p.read_text(encoding="utf-8"), re.M)]
    jvm_tests = [p for p in all_tests if p not in android_tests]
    report["android_tests_require_gradle"] = [str(p.relative_to(repo)) for p in android_tests]
    files = [source / f"{name}.kt" for name in names] + jvm_tests
    # Include all app/test/config/tool/fixture bytes, not only pure JVM compilation inputs.
    # Validation outputs and machine-local files are deliberately excluded from this snapshot.
    def snapshot() -> list[dict[str, str]]:
        paths = sorted(p for p in app.rglob("*") if p.is_file() and
                       not any(part in {"build", ".gradle", "__pycache__", "validation"} for part in p.relative_to(app).parts) and
                       p.name != "local.properties")
        return [{"path": str(p.relative_to(repo)), "sha256": hashlib.sha256(p.read_bytes()).hexdigest()} for p in paths]
    report["inputs"] = snapshot()
    compiled = args.output / "browser-jvm-tests.jar"

    def step(name: str, command: list[str], timeout: int = 180) -> None:
        started = time.monotonic()
        result = subprocess.run(command, cwd=repo, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
        output = result.stdout + result.stderr
        (args.output / f"{name}.txt").write_text(output, encoding="utf-8")
        report["steps"].append({"name": name, "command": command, "exit_code": result.returncode,
                                "seconds": round(time.monotonic() - started, 3), "output": output})
        print(f"{name}: exit {result.returncode}", flush=True)
        print(output, end="", flush=True)
        if result.returncode:
            raise RuntimeError(f"{name} failed")

    try:
        step("kotlin-jvm", [java, "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                             "-jvm-target", "17", "-classpath", cp, "-d", str(compiled), *map(str, files)])
        syntax_jar = args.output / "browser-syntax-check.jar"
        step("syntax-tool", [java, "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                             "-jvm-target", "17", "-classpath", cp, "-d", str(syntax_jar), str(app / "tools/KotlinSyntaxCheck.kt")])
        step("syntax-only", [java, "-cp", str(syntax_jar) + os.pathsep + cp, "KotlinSyntaxCheckKt", str(app)])
        suites = []
        for path in jvm_tests:
            suites += ["dev.omniflow.omniflow." + name for name in re.findall(r"^class (\w+Test)\b", path.read_text(encoding="utf-8"), re.M)]
        runtime = str(compiled) + os.pathsep + str(app / "app/src/test/resources") + os.pathsep + cp
        step("junit", [java, "-cp", runtime, "org.junit.runner.JUnitCore", *suites])
        step("fixture-service", [sys.executable, "-m", "unittest", "discover", "-s", str(app / "tools"), "-p", "test_fixture_server.py", "-v"])
        # The fixture and Java child deliberately share one process lifetime/network namespace.
        with FixtureCluster() as cluster:
            step("production-verifier-fixture", [java, "-cp", runtime,
                "dev.omniflow.omniflow.BrowserMediaFixtureSmoke", cluster.primary.origin, cluster.peer.origin])
        if report["inputs"] != snapshot():
            raise RuntimeError("Sources changed during validation; rerun on one snapshot")
        report["status"] = "PASS"
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        report["status"] = "FAILED"
        report["reason"] = str(error)
        print(f"FAILED: {error}", file=sys.stderr)
    (args.output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
