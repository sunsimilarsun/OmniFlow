# P0 B4.2 integration gate — 2026-10-23

## Purpose and exact source baseline

This **Draft integration PR** combines the feature trees underlying PR #26 (media library quota/HLS request scope), #27 (anonymous repeated range telemetry), and #28 (reuse existing saved content) on the current `main` baseline.

- Main baseline: `f5e931257c23a89f45ca683e3541219c6e3f4e41`, including no automatic APK artifact upload or Preview Release and 3-day retention for manually requested APKs.
- Media implementation head: `e2953b52e04fd147201917a8cfd4b6765cc52ab1` (contains #26 and #27 through stacked branch ancestry).
- Merge strategy: take the **media feature's changed source, tests, scripts and feature docs**, but use the **latest main workflow** with three B4.2 verification steps. Keep all unrelated main updates, existing README, current roadmap, cleanup policy and cleanup workflow.
- This PR is not an assertion of successful Android compilation or device acceptance. It must remain Draft until the gates below pass.

## P0 execution checklist

| Gate | Status at integration | Required evidence |
| --- | --- | --- |
| Hosted runner availability | **Blocked** | Job starts and reports nonempty steps (previous main run #236, even after re-run, failed with `steps=[]` and `runner_id=0`). Verify Actions billing/quota/runner entitlement outside source code. |
| Source structure | Source guard wiring reviewed; **no SDK compilation** | Run `python3 tools/verify_media_b42.py`, `python3 tools/verify_media_b42b.py`, `python3 tools/verify_saved_media_reuse.py` |
| JVM/Flutter | **Not executed for integration** | `bash scripts/bootstrap.sh`; `cd android && ./gradlew :app:testDebugUnitTest --no-daemon`; `flutter analyze --no-fatal-infos`; `flutter test` |
| Android debug | **Not executed for integration** | Build `flutter build apk --debug` for this PR's commit |
| Android profile | **Not executed for integration** | Manual workflow dispatch with `build_profile=true` and profile artifact enabled; never infer main package upgrade behavior from isolated profile package |
| Main-package data upgrade | **Pending real device** | Install matching package/signature over existing app **without uninstall/clear-data**; confirm old DownloadIndex, cache, preferences and rules intact |
| Same complete URL, existing download | **Pending real device** | COMPLETED and downloading/paused/failed/busy states: reopen from browser independent-play and save-and-play; no new AddDownload; completed content plays with network offline |
| Signed URL changed | **Pending real device** | Same origin/path with different query only offers existing completed resource for explicit human choice; no automatic URL-key aliasing or implicit network fallback |
| Rapid double taps | **Pending real device** | Only one download created for a fresh resource; repeated request while old task/index becomes visible does not reset it |
| Capacity/HLS & counters | **Pending real device** | 512 MiB safety stop, persisted partial data and recovery; HLS same-origin/directory request context boundaries; overlapping Range is **measurement**, not guaranteed byte reduction |
| Router regression | **Pending real device** | Cold-start lazy loading, native Router and IME action, explicit failure with no automatic alternate App, Adblock/text-reader/sniffing intact |

## Release constraints

Do **not** merge/deploy as a finished fix solely because these source files exist. Never delete user download caches or DownloadIndex to recover a failing test. First unblock CI and record matching commit SHA, app package ID, Android version and media URL class (without revealing signed tokens).

No automatic Preview Release or Actions APK artifact on ordinary pushes/PR builds. For device testing use manual workflow_dispatch (3-day artifact retention), preserve a local rollback APK before any in-place upgrade.

## Dependency cleanup after successful validation

When this integration PR is finally validated and merged into main, mark the three source Draft PRs (#26/#27/#28) as superseded by the integration merge; do not merge the same stacked commits separately, and do not delete their history. Reassess #30 mainline-cleanup PR against the integrated code before merging it.

## 2026-10-23 additional P0 source hardening (not full Android acceptance)

- `MediaHlsScope.httpsUri()` now rejects terminal `/..` and `/.` path segments, in addition to embedded or percent-encoded traversal aliases. Guarded by new Kotlin JVM cases and `tools/verify_media_b42.py`. A normalized segment URL must not escape a playlist's same-directory header context.
- `MediaPendingSaveGuard` now preserves live 30-second admission records under the 64-token limit; it no longer evicts the oldest live record when overloaded. Invalid TTL or capacity parameters fail immediately.
- Admission is explicitly `ACCEPTED`, `DUPLICATE`, or `SATURATED`. The download controller reuses existing pending tasks only for `DUPLICATE`; when saturated it returns `AddResult.THROTTLED` and the browser explains the temporary limit **without claiming a new download was started or opening a non-existent saved task**. Tests and static guard updated.
- The two pure Kotlin helpers were also compiled using a portable command-line Kotlin/JVM smoke test with valid/suspicious HLS paths, duplicate claims, queue saturation, and expiry; the smoke test **passed**. This is **not** equivalent to executing Android Gradle JUnit/Flutter tests or a device build; those gates above remain outstanding.

No disk cache, DownloadIndex schema, stored URL identity, app package ID or Router cold-start loading was changed by these fixes.

## 2026-10-23 HLS segment header lookup hot-path optimization

- A lazy immutable `MediaHlsHeaderIndex` now groups saved HLS origin/directory metadata and selects the longest matching directory after parsing the child URL once. The index is built on first explicit media request, never during Router cold start.
- Persisted SharedPreferences values/JSON no longer need a full scan and parse for **every HLS segment**. The cached index is invalidated on successful `rememberHeaders` and explicit `remove`, without changing DownloadIndex, SimpleCache, saved downloads or URL identity.
- Exact resource-specific headers still override directory scopes. Malformed or conflicting scopes fail closed. The HLS index only retains sanitized Referer/User-Agent; Cookie and Authorization cannot become inherited headers.
- New Kotlin JUnit tests cover specificity, conflicting same-depth scopes, untrusted path traversal, origin isolation, disallowed header names and empty more-specific overrides. CI and Windows bootstrap now include the new helper/test. Full Gradle/Flutter compilation and real-device performance metrics remain **pending**.

## 2026-10-23 bounded library scan correctness audit

The previous `all()` method stopped after reading the **first** 100 download-index records, then sorted only those records. The index cursor does not guarantee newest-first order, so downloads updated after the first 100 entries could be missing. `suggestCompletedByLocation` also searched only this UI subset and could miss a completed signed-URL candidate.

- `MediaRecentItems` is a bounded min-heap (O(N log K) time, O(K) memory), selecting the newest K entries independent of cursor order; it does not mutate existing media or index rows.
- The download manager UI now keeps active jobs plus the newest persisted entries within its existing 100-row display cap. Older records remain safely stored; UI pagination is a separate future improvement.
- Saved-version candidate lookup reads **all completed records** from the persisted index, filters by the existing origin/path/kind safety conditions, and selects only the six newest matching suggestions. It never treats changed signed URLs as the same cache identity.
- Kotlin JUnit tests cover input ordering, >100 records, tie-breaking, capacity, and invalid limits; bootstrap for Windows/Linux and the structural guard include the helper.
- This does **not** yet address Media3 SQLite cursor reads on the UI thread; source documentation says these can be slow. That is a separate threading/lifecycle refactor, not silently claimed resolved here.

### 2026-10-23 P0 verification scripting follow-up

After switching saved-version candidate lookup to `downloadIndex.getDownloads(Download.STATE_COMPLETED)`, the old string-assertion expecting `it.state == Download.STATE_COMPLETED` was stale and would report a false negative. The Python structural check now verifies the index-level completed filter and the safe type-match before enqueueing the candidate suggestion. Windows verifier also sets `PYTHONUTF8=1` inside its process, to read UTF-8 native source reliably regardless of the system ANSI codepage.
