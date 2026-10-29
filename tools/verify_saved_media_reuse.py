#!/usr/bin/env python3
"""R6: Media owns saved reuse; Browser only hands off an explicit media choice.

Static generated-host checks only: not downloaded bytes, playback or APK proof.
"""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "android/app/src/main/kotlin/dev/omniflow/omniflow"
browser = (src / "BrowserActivity.kt").read_text(encoding="utf-8")
store = (src / "MediaOfflineDownloads.kt").read_text(encoding="utf-8")
player = (src / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
owner = (src / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
router = (src / "RouterEntryActivity.kt").read_text(encoding="utf-8")
pending = (src / "MediaPendingSaveGuard.kt").read_text(encoding="utf-8")
match = (src / "MediaSavedCandidateMatch.kt").read_text(encoding="utf-8")
core_entry = (src / "FeatureEntryPoints.kt").read_text(encoding="utf-8")

# The source of truth for exact-URL reuse and durable media downloads is Media.
for token in (
    "enum class ReuseMode",
    "ReuseMode.COMPLETED -> {",
    "when (completedCacheEvidence(context, completed))",
    "MediaCompletedCachePolicy.Evidence.MISSING ->",
    "MediaCompletedCachePolicy.Evidence.VERIFIED -> Unit",
    "return AddResult.ALREADY_COMPLETE",
    "ReuseMode.IN_PROGRESS -> return AddResult.ALREADY_DOWNLOADING",
    "ReuseMode.PAUSED -> return AddResult.PAUSED",
    "ReuseMode.FAILED -> return AddResult.FAILED",
    "ReuseMode.BUSY -> return AddResult.BUSY",
    "fun reuseModeForState(state: Int?): ReuseMode",
    "fun reuseMode(context: Context, url: String)",
):
    assert token in store, token
enqueue = store[store.index("fun enqueue(context: Context, url: String"):store.index("fun retry(context: Context,")]
assert enqueue.index("when (reuseMode(context, url))") < enqueue.index("DownloadService.sendAddDownload(")
assert enqueue.count("DownloadService.sendAddDownload(") == 1
assert "rememberHeaders(context, url, safeHeaders, kind)" in enqueue
assert "pendingSaves.admit(id, SystemClock.elapsedRealtime())" in enqueue
assert "pendingSaves.release(id)" in enqueue
assert "@Synchronized" in store

# A concurrent double-click cannot re-add a completed or already pending URL.
for token in (
    "fun claim(id: String, nowMs: Long): Boolean",
    "fun release(id: String)",
    "fun admit(id: String, nowMs: Long): Admission",
    "if (recent.size >= maxPending) return Admission.SATURATED",
    "if (recent.containsKey(id)) return Admission.DUPLICATE",
    "require(maxPending > 0)",
    "require(ttlMs > 0L)",
):
    assert token in pending, token
assert "Admission.SATURATED -> return AddResult.THROTTLED" in store
assert "Admission.DUPLICATE -> return AddResult.ALREADY_DOWNLOADING" in store

# The Media player checks the actual saved index before deciding offline mode.
for token in (
    "MediaOfflineDownloads.listSource(this)",
    "val reuse=MediaOfflineDownloads.reuseModeForState(task?.state)",
    "val offline=requestedOffline||requestedStrict||reuse!=MediaOfflineDownloads.ReuseMode.NONE",
    "val strict=requestedStrict||reuse==MediaOfflineDownloads.ReuseMode.COMPLETED",
    "MediaOfflineDownloads.enqueue(this,item.url,item.kind,item.headers())",
    "MediaOfflineDownloads.AddResult.ALREADY_COMPLETE",
    "Download.STATE_COMPLETED->rows.add(",
):
    assert token in player, token
assert "strictOffline = cacheOnly" in owner
assert "MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly)" in owner
assert "else if (cacheOnly)" in owner
assert "严格离线缓存不可用；未回退网络" in owner
assert "cacheSource.setUpstreamDataSourceFactory(null)" in store

# Browser intentionally has no Media3 implementation references or fake receipts.
for forbidden in (
    "MediaOfflineDownloads", "MediaPlayerActivity::class.java",
    "MediaPlaylistStore", "MediaDownloadPresentation",
    "MediaDownloadsActivity", "MediaDownloadService",
):
    assert forbidden not in browser, forbidden
assert "FeatureEntryPoints.MEDIA_PLAYER_ACTIVITY" in browser
assert "FeatureEntryPoints.mediaResume(this)" in browser
assert "ModulePreferences.isEnabled(this, FeatureEntryPoints.MEDIA)" in browser
assert "不会直接创建下载任务" in browser
assert "无法确认外部下载是否成功" in browser
assert "const val MEDIA_PLAYER_ACTIVITY" in core_entry

# Signed URL changes are candidates, never evidence to download or auto-play.
for token in (
    "fun sameLocationDifferentQuery(current: String, saved: String)",
    "first.origin == second.origin",
    "first.path == second.path",
    "first.query != second.query",
):
    assert token in match, token
assert "MediaSavedCandidateMatch.sameLocationDifferentQuery(safe, existingUrl)" in store
assert "val cursor = index.getDownloads(Download.STATE_COMPLETED)" in store
assert "fun suggestCompletedByLocation(" in store
assert "getDownloads()" in store
assert "while (it.moveToNext())" in store
assert "recent.newestFirst()" in store
assert "return all(context).asSequence()" not in store
assert "merged.size < 100" not in store
assert "MediaOfflineDownloads" not in router

# Ensure previously shipped Kotlin behavioral tests still exist in the host.
tests = root / "android/app/src/test/kotlin/dev/omniflow/omniflow"
for name in (
    "MediaPendingSaveGuardTest.kt", "MediaSavedCandidateMatchTest.kt",
    "MediaSavedReuseTest.kt",
):
    assert (tests / name).exists(), name
for bootstrap in ("bootstrap.sh", "bootstrap.ps1"):
    b = (root / "scripts" / bootstrap).read_text(encoding="utf-8-sig")
    for name in ("MediaPendingSaveGuard.kt", "MediaPendingSaveGuardTest.kt",
                 "MediaSavedReuseTest.kt", "MediaRecentItems.kt", "MediaRecentItemsTest.kt"):
        assert name in b, name
assert (root / "native/android/test/MediaRecentItemsTest.kt").exists()
print("PASS (source): Media retains exact saved reuse and cache-only behavior; Browser no longer owns downloads.")
