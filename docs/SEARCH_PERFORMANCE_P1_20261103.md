# Search P1: startup, frame pacing and optimized APK candidate

## Baseline and delivery boundary

- Baseline: `main` / `3e7fdb9467e57a443308f277f62fe59ddd426642`, merged PR #133, Search `0.25.0-dev+14`.
- Candidate: `0.25.1-perf+15`, same installation identity `dev.omniflow.search`.
- Scope: Search only. No feature removal, storage/schema changes, private-data index, resident service or new runtime dependency.
- GitHub Actions remain manual-only. No workflow invocation or main merge is part of this change.
- This is a source candidate, NOT a new verified APK or a measured speed/size claim.

## Implemented

| Area | Change | Boundary |
| --- | --- | --- |
| Keyboard readiness | Read appearance/keyboard preferences before the potentially larger rules JSON; release keyboard readiness on the main thread before rule loading finishes | Saved keyboard-off preference is respected; queries wait for valid rules/scopes, failures do not use default scopes |
| First frame | Avoid repainting the constructor's default palette before real preferences; defer glass subwindow creation until after the initial host draw | The initial host remains usable translucent UI, not a blank placeholder |
| Input latency | Remove the fixed 180 ms wait. First input or input after an idle gap starts immediately; bursts coalesce for 48 ms | The 180 ms idle threshold is not a delay; cancellation, generation guards and the bounded worker queue remain |
| Result/source binding | First small batch is immediate; remaining rows use `postOnAnimation`; at most four binds or a 1.5 ms soft bind budget per callback | One slow bind cannot be preempted. This is not a 1.5 ms whole-frame guarantee. No result truncation; new input/scope/lifecycle cancels stale batches |
| Blur geometry | Sync only on layout/scroll/system blur changes; reuse geometry buffers; update existing windows only when bounds changed | Current UI uses layout/scroll geometry. Future transform-only animations must explicitly invalidate geometry or extend tracking |
| Blur creation | Create at most two missing blur windows per sync; dismiss stale ones before creating replacements | Hard window cap retained even during replacement; full-screen blur/screenshot capture not introduced |
| Refresh rate | API 35+ result and source views vote for the HIGH category; reduced-motion preference uses DEFAULT | No forced display mode, busy drawing loop or guaranteed 120/144 fps; system/hardware/power policy decides |
| Packaging | Release enables R8 + resource shrinking + optimized default ProGuard rules; AGP 8.13.2 optimized-resource flag enabled | Debug unchanged. No blanket keep rules, ABI/locale pruning or disabled safety checks |
| Measurement build | Add non-debuggable `benchmark` variant inheriting Release, signed with the local debug key | NOT production signing. Certificate must match the installed preview before upgrading |

## Evidence actually executed in this session

- Pure Kotlin compiler/JVM: **15 policy/batching cases passed**. Includes empty lists, cancellation, stale delivered callbacks, rapid replacement, time budget and completion ordering. This is not Android JUnit/instrumentation.
- `python -m unittest tools.test_search_performance -v`: **11 passed**. Includes source guards and parser/ZIP accounting using synthetic fixtures, not device measurements.
- The two updated existing Product UI assertions (keyboard readiness and forward version) also passed locally; the remaining existing suite was not run.
- Baseline `SearchMainActivity.kt` transferred into the local workspace with verified Git blob SHA `a0b5caa50635d5844a3b67a11ba5833d02d63554` before editing.
- Android Gradle, full existing regression suite, actual JUnit, Lint, R8 output, APK signature/size, installation/upgrade and device performance: **NOT RUN**. This environment has no Android SDK/Gradle/ADB device.
- Existing Product UI gate must follow `preferencesLoaded` rather than complete rules loading, while retaining keyboard-off/focus/retry guards. Version gate accepts later versions rather than pinning 0.25.0.

## Local Windows build and measurement

Run the existing regression gates plus the new gate before delivery. Do not delete or skip an old gate just because a source spelling changed.

```powershell
python -m unittest discover -s tools -p 'test_search_*.py'
powershell -File scripts/build_search_performance.ps1
```

The build script requires JDK17, SDK36 and the configured Gradle. It runs `testDebugUnitTest`, `assembleBenchmark`, `lintBenchmark` locally, never Actions. Output: `apps/search/app/build/outputs/apk/benchmark/app-benchmark.apk`. Do not use the old Debug-only build to claim R8 savings.

APK breakdown (Python 3.11+; use actual paths to both artifacts):

```powershell
python tools/measure_search_performance.py --apk apps/search/app/build/outputs/apk/benchmark/app-benchmark.apk --baseline-apk C:/path/to/previous.apk --out perf-apk.json
```

Compare both the old shipped Debug APK and a same-baseline optimized build. Debug-to-optimized savings combine packaging and code changes; they do not isolate runtime tuning. The tool reports ZIP compressed/uncompressed bytes, overhead, SHA-256 and native ABIs; it does not verify the certificate. If no `.so` exists, ARM64 filtering does not reduce this APK.

After explicitly installing a matching-signature candidate, collect process-cold startup samples (this command force-stops and launches Search only; it does not clear data):

```powershell
python tools/measure_search_performance.py --serial DEVICE_SERIAL --measure-startup --iterations 10 --out perf-startup.json
```

After a manual typing/scroll/menu test, read frame records; replace 120 with the actually selected/observed display rate:

```powershell
python tools/measure_search_performance.py --serial DEVICE_SERIAL --collect-frames --refresh-hz 120 --out perf-frames.json
```

`am start TotalTime` is not keyboard-ready or fully-drawn time. `gfxinfo` durations are not displayed FPS; its over-budget fraction is a proxy, not FrameTimeline jank. Empty/failed samples remain missing/errors, not zero. Fix device, refresh rate, thermal/power state, data size, installed apps and IME for before/after comparisons; use Perfetto for real frame-deadline/IME investigations.

## Device gate and remaining work

Verify: keyboard on/off; cold launch/share launch; return from permission/pickers; rapid Chinese/pinyin input; scope switches during staged binding; immediate app/shortcut clicks; backgrounding mid-batch; large source lists; rotation; denied/revoked permissions; blur off/on; scroll/IME blur alignment; no leaked windows; Release-only assistant/services/shortcut/JSON paths after R8; same-signature upgrade without data loss.

The existing cold launcher/pinyin index, icon resolver, full-list recycling and Baseline/Startup Profiles are not rewritten in this batch. Profile those next instead of inventing unmeasured gains or increasing cache/resident memory indiscriminately.

Official technical references:
- https://developer.android.com/topic/performance/app-optimization/enable-app-optimization
- https://developer.android.com/develop/ui/views/animations/adaptive-refresh-rate
- https://developer.android.com/topic/performance/appstartup/analysis-optimization
