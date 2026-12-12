#!/usr/bin/env python3
"""Compile the actual Browser sender and Media receiver codecs together, without an Android APK.

Usage: python apps/media/tools/check_browser_codec_interop.py --browser-checkout PATH
       --jvm-jars PATH_TO_KOTLIN_JUNIT_JSON_JARS --output-dir SCRATCH_EVIDENCE

This checks wire compatibility only. It is not Android IPC, installation, URI-grant or playback evidence.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile


TEST_SOURCE = r'''
package dev.omniflow.media
import dev.omniflow.omniflow.BrowserMediaHandoffContract as Browser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MediaBrowserCodecInteropTest {
    private fun request(operation: String = "play_and_save", id: String = "interop-001") = Browser.prepare(
        operation, "https://cdn.example.org/video.mp4?quality=1080&sig=one%2Btwo",
        "Video", "video/mp4", "https://watch.example.org/watch?private=1",
        mapOf("User-Agent" to "OmniFlow-Test/1.0", "Referer" to "https://watch.example.org/"), id)

    @Test fun frozenNamespaceSizeAndIdLimitsMatch() {
        assertEquals(Browser.ACTION, MediaHandoffContract.ACTION)
        assertEquals(Browser.TARGET_PACKAGE, MediaHandoffContract.TARGET_PACKAGE)
        assertEquals(Browser.EXTRA_REQUEST, MediaHandoffContract.EXTRA_REQUEST)
        assertEquals(Browser.MAX_JSON_BYTES, MediaHandoffContract.MAX_BYTES)
        assertNotNull(MediaHandoffContract.parse(Browser.encode(request(id = "x".repeat(128)))).request)
    }
    @Test fun productionBrowserRequestRoundTripsThroughMediaAndBack() {
        for (operation in listOf("play", "download", "play_and_save")) {
            val original = request(operation)
            val parsed = MediaHandoffContract.parse(Browser.encode(original))
            assertNull(parsed.reason)
            val media = parsed.request!!
            assertEquals(original.uri, media.uri)
            assertEquals(original.requestContext!!.headers, media.headers)
            val back = Browser.decodeRequest(media.toJson())
            assertEquals(original, back)
        }
    }
    @Test fun libraryRoundTripsWithoutContextOrUri() {
        val original = Browser.prepare("open_library", requestId = "library-001")
        val received = MediaHandoffContract.parse(Browser.encode(original)).request!!
        assertEquals(original, Browser.decodeRequest(received.toJson()))
    }
    @Test fun actualBrowserFixtureIsAccepted() {
        val json = File(System.getProperty("browser.fixture")).readText()
        val browser = Browser.decodeRequest(json)
        val media = MediaHandoffContract.parse(json).request!!
        assertEquals(browser.uri, media.uri)
        assertEquals(browser.requestContext!!.headers, media.headers)
        assertEquals(browser, Browser.decodeRequest(media.toJson()))
    }
    @Test fun everyMediaReceiptStatusDecodesInProductionBrowser() {
        for (status in listOf("accepted", "reused", "rejected")) {
            val encoded = MediaHandoffContract.Receipt("interop-001", status,
                if (status == "rejected") null else "a".repeat(64),
                if (status == "rejected") "INVALID_REQUEST" else null).toJson()
            assertFalse(JSONObject(encoded).has("version"))
            val decoded = Browser.decodeReceipt(encoded, "interop-001")
            assertEquals(status, decoded.status)
        }
    }
    @Test fun unknownFixedMediaReasonsAreSafelyMappedByCurrentBrowser() {
        val receipt = MediaHandoffContract.Receipt("interop-001", "rejected", reason = "CONTEXT_UNSUPPORTED")
        assertEquals("unavailable", Browser.decodeReceipt(receipt.toJson(), "interop-001").reason)
        val accepted = MediaHandoffContract.Receipt("interop-001", "reused", "a".repeat(64), "TASK_PAUSED")
        assertNull(Browser.decodeReceipt(accepted.toJson(), "interop-001").reason)
    }
    @Test fun mismatchedReceiptCannotBeConsumedByBrowser() {
        val encoded = MediaHandoffContract.Receipt("wrong-id", "accepted", "a".repeat(64)).toJson()
        assertTrue(runCatching { Browser.decodeReceipt(encoded, "interop-001") }.isFailure)
    }
    @Test fun scopedContextCannotClaimAnotherResourceOrigin() {
        val raw = JSONObject(Browser.encode(request()))
        raw.getJSONObject("requestContext").put("resourceOrigin", "https://other.example.org/")
        assertEquals("CONTEXT_UNSUPPORTED", MediaHandoffContract.parse(raw.toString()).reason)
    }
    @Test fun ipv6AndNonDefaultPortsUseSameCanonicalScope() {
        val original = Browser.prepare("play", "https://[2001:db8::1]:8443/movie.mp4", safeHeaders = mapOf("User-Agent" to "UA"), requestId = "ipv6-001")
        val parsed = MediaHandoffContract.parse(Browser.encode(original)).request!!
        assertEquals(original, Browser.decodeRequest(parsed.toJson()))
    }
}
'''


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browser-checkout", type=Path, required=True)
    parser.add_argument("--jvm-jars", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path)
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[3]
    output = args.output_dir or Path(tempfile.mkdtemp(prefix="media-browser-codecs-"))
    output.mkdir(parents=True, exist_ok=True)
    source = output / "sources"
    source.mkdir(exist_ok=True)
    files = {
        "BrowserMediaHandoffContract.kt": args.browser_checkout / "apps/browser/app/src/main/java/dev/omniflow/omniflow/BrowserMediaHandoffContract.kt",
        "MediaHandoffContract.kt": repo / "apps/media/app/src/main/java/dev/omniflow/media/MediaHandoffContract.kt",
        "MediaPortableJsonGuard.kt": repo / "native/android/MediaPortableJsonGuard.kt",
        "browser-play-and-save.v1.json": args.browser_checkout / "apps/browser/contract-fixtures/play-and-save.v1.json",
    }
    evidence = {"scope": "Host JVM cross-codec test; not Android IPC or dual APK testing", "sources": {}}
    for name, path in files.items():
        data = path.read_bytes()
        (source / name).write_bytes(data)
        evidence["sources"][name] = {"path": str(path.resolve()), "sha256": hashlib.sha256(data).hexdigest()}
    test = source / "MediaBrowserCodecInteropTest.kt"
    test.write_text(TEST_SOURCE, encoding="utf-8")
    jars = sorted(args.jvm_jars.glob("*.jar"))
    if not jars:
        raise SystemExit("--jvm-jars must contain the Kotlin compiler/stdlib, JUnit 4, Hamcrest and org.json jars")
    classpath = os.pathsep.join(str(path.resolve()) for path in jars)
    classes = output / "classes"
    classes.mkdir(exist_ok=True)
    compile_command = ["java", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(classes),
        *[str(path) for path in sorted(source.glob("*.kt"))]]
    compiler = subprocess.run(compile_command, capture_output=True, text=True)
    (output / "compiler.log").write_text(compiler.stdout + compiler.stderr, encoding="utf-8")
    evidence["compiler_exit"] = compiler.returncode
    if compiler.returncode:
        print(compiler.stdout + compiler.stderr)
        evidence["test_exit"] = None
        code = compiler.returncode
    else:
        test_command = ["java", "-Dfile.encoding=UTF-8", "-Dbrowser.fixture=" + str(source / "browser-play-and-save.v1.json"),
            "-cp", str(classes) + os.pathsep + classpath, "org.junit.runner.JUnitCore", "dev.omniflow.media.MediaBrowserCodecInteropTest"]
        result = subprocess.run(test_command, capture_output=True, text=True)
        (output / "junit.log").write_text(result.stdout + result.stderr, encoding="utf-8")
        evidence["test_exit"] = result.returncode
        print(result.stdout + result.stderr)
        code = result.returncode
    (output / "evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Evidence:", output / "evidence.json")
    return code


if __name__ == "__main__":
    raise SystemExit(main())
