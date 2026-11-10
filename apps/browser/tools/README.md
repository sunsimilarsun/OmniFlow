# Browser local validation

These tools belong to the standalone Browser application. None invokes GitHub Actions,
pushes a branch, installs an APK, clears app data, or changes another application's state.

## Production JVM and syntax checks

```text
python apps/browser/tools/verify_jvm.py --toolchain <JVM_JAR_DIRECTORY> --output <NEW_OUTPUT_DIRECTORY>
```

The pinned JAR list is in `apps/browser/README.md` and enforced by `PINNED_JARS` in
`verify_jvm.py`. Use a dedicated directory containing exactly those JARs; missing or
additional JARs fail validation before compilation, preventing old versions from
shadowing the selected classes. OkHttp 5 uses `okhttp-jvm-5.4.0.jar` for this runner;
the retained `okhttp3.mockwebserver` API requires both `mockwebserver-5.4.0.jar` and
`mockwebserver3-5.4.0.jar`, plus `okio-jvm-3.17.0.jar`. Use `json-20260814.jar` for JSON.
The runner compiles the production
pure Kotlin classes, runs JUnit and real HTTP checks, and uses the committed
`KotlinSyntaxCheck.kt` for grammar parsing only. It records commands, outputs and
SHA-256 for toolchain JARs and app source/configuration/tools/fixtures, and fails if app inputs change during
the run. It does not run Android Gradle, resolve Android symbols, build an APK, or test
WebView on a device. Recorded results are under `apps/browser/validation/`.

## Executed HTTP checks

The dynamic media snapshot can also be checked without a browser or network:

```text
node apps/browser/tools/test_dynamic_media_scan.js
```

This executes the actual production JavaScript in a Node VM with bounded synthetic DOM,
resource history and frame fixtures. It checks selection, budgets, deduplication and
protection priority; it does not prove Android WebView behavior or site compatibility.

From the repository root:

```text
python -m unittest discover -s apps/browser/tools -p test_fixture_server.py -v
python apps/browser/tools/fixture_server.py --port 8765 --peer-port 8766
```

The fixture server binds to loopback by default. On an attached Android device:

```text
adb reverse tcp:8765 tcp:8765
adb reverse tcp:8766 tcp:8766
```

Open `http://127.0.0.1:8765/` in **OmniFlow Browser**. The second origin uses port 8766.
The 15 committed media files are synthetic and reusable without external downloads.
Regeneration requires local FFmpeg: `python apps/browser/tools/generate_fixtures.py`.

| Endpoint | Acceptance purpose |
| --- | --- |
| `/media/sample.mp4`, `/media/no-extension`, `/media/sample.wav` | Actual MP4, MIME-based detection, audio |
| `/hls/master.m3u8` | 160×90 / 320×180 variants; relative media playlists and TS segments |
| `/dash/manifest.mpd` | Actual MPD, init and media M4S; parser must state unsupported features |
| `/dash/protected.mpd`, `/hls/protected.m3u8` | Protection markers only; no DRM keys, license endpoint, or DRM bypass |
| `/dynamic.html` | User-triggered dynamic `video`/`source` insertion |
| `/frames.html` | Same-origin and cross-origin iframe observation boundaries |
| `/blob.html`, `/mse.html` | Blob object URLs and MSE fragments are not independently shareable sources |
| `/redirect.mp4`, `/cross-origin.mp4`, `/loop.mp4` | Same/cross-origin redirects; redirect bound |
| `/forbidden.mp4`, `/expired.mp4`, `/missing.mp4` | 403 / 410 / 404 feedback |
| `/headers.html`, `/headers.mp4` | Nonempty User-Agent plus same-origin Referer required |
| `/login.html`, `/cookie.mp4` | Synthetic HttpOnly `fixture_session=yes`; default handoff must not export it |
| `/head-405.mp4` | HEAD rejected while bounded GET is available |
| `/large.mp4`, `/slow.mp4` | Range ignored with 4 MiB response; two-second response delay |
| `/navigation.html`, `/burst.html` | Navigation isolation; repeated sources and finite fragment pressure |
| `/capabilities.html` | File selection, media fullscreen, camera/location permission prompts |
| `/stats` | Request/byte counts and presence booleans; never credentials, query values, or arbitrary paths |

The Python suite checks real HTTP responses and corpus structure. It does **not** prove
WebView discovery, Android permission prompts, Media receiver behavior, APK independence,
or playback. Run those on the actual built APK and record results separately.

## Windows APK build

Requirements: Windows, JDK 17, Gradle 8.13, Android SDK API 36 and build-tools.
Run from the full checkout; do not use a source-only replacement bundle.

```powershell
.\apps\browser\tools\build_browser.ps1 `
  -Gradle 'D:\Android\gradle-8.13\bin\gradle.bat' `
  -AndroidSdk 'D:\Android\Sdk' `
  -Output 'D:\Android\Builds\OmniFlow-Browser-v1-test'
```

Add `-IncludeDebug` only when a separate diagnostic APK is useful. The default benchmark
variant is optimized and signed with the local Android debug certificate; it is not a
production-signed release. The script runs unit tests and lint, checks package/version,
APK v2 signature, native ABI contents, SHA-256 and byte size, then copies accepted APKs
into the new output folder with `build-result.json`. It refuses Linux/macOS before Gradle.
The application is Kotlin/WebView; an APK with no native `.so` libraries is reported
explicitly rather than being falsely described as a native ARM64 binary.

## Repeatable performance collection on Windows

Use an installed APK and authorized Android device. Start the fixture service and reverse
the two ports first. These commands force-stop **only Browser** for each cold-start sample.
They do not clear Browser data or manipulate Search or Media.

```powershell
# Benchmark: set the actual persistent UI switch first and confirm the script prompt.
.\apps\browser\tools\measure_browser.ps1 -Mode ManualBenchmark -Sniffing off -Repeats 5
.\apps\browser\tools\measure_browser.ps1 -Mode ManualBenchmark -Sniffing on -Repeats 5

# Debug only: sends the test extra accepted by a debuggable Browser build.
.\apps\browser\tools\measure_browser.ps1 -Mode DebugExtra -Sniffing off -Repeats 5
.\apps\browser\tools\measure_browser.ps1 -Mode DebugExtra -Sniffing on -Repeats 5
```

Reports include each `am start -W` sample, PSS snapshot, raw `gfxinfo`, package/device/WebView
identity and a UI hierarchy snapshot. The script only accepts localhost fixture URLs without
queries or credentials because launch output is recorded. Inspect UI evidence for the actual
media-detection state. Benchmark state is manually selected; the report identifies that fact.

`TotalTime` measures Android activity launch, not webpage first paint. WebView renderer memory
can be separate from the Browser process. A static gfxinfo dump does not prove scroll frame
rate; run the same controlled scroll interaction and inspect a device trace when that metric
is required. APK installation, real Browser→Media continuation after Browser closure, and
Windows script execution remain **UNVERIFIED** until they are actually performed.
