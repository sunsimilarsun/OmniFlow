#!/usr/bin/env python3
"""Regression: reopening exact saved URL must reuse cache and never duplicate downloads."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=root/"android/app/src/main/kotlin/dev/omniflow/omniflow"
browser=(src/"BrowserActivity.kt").read_text(encoding="utf-8")
store=(src/"MediaOfflineDownloads.kt").read_text(encoding="utf-8")
player=(src/"MediaPlayerActivity.kt").read_text(encoding="utf-8")
owner=(src/"PlaybackSessionOwner.kt").read_text(encoding="utf-8")
router=(src/"RouterEntryActivity.kt").read_text(encoding="utf-8")
for token in (
    "enum class ReuseMode", "ReuseMode.COMPLETED -> {",
    "ReuseMode.IN_PROGRESS -> return AddResult.ALREADY_DOWNLOADING",
    "ReuseMode.PAUSED -> return AddResult.PAUSED",
    "ReuseMode.FAILED -> return AddResult.FAILED",
    "ReuseMode.BUSY -> return AddResult.BUSY",
    "fun reuseModeForState(state: Int?): ReuseMode",
    "fun reuseMode(context: Context, url: String)",
):
    assert token in store,token
before_enqueue=store[store.index("fun enqueue(context: Context, url: String"):store.index("fun retry(context: Context,")]
assert before_enqueue.index("when (reuseMode(context, url))") < before_enqueue.index("DownloadService.sendAddDownload(")
assert "completedCacheEvidence(context, completed)" in before_enqueue
assert "MediaCompletedCachePolicy.Evidence.MISSING" in before_enqueue
assert "return AddResult.ALREADY_COMPLETE" in before_enqueue
assert before_enqueue.index("completedCacheEvidence(context, completed)") < before_enqueue.index("return AddResult.ALREADY_COMPLETE")
assert "ContentMetadata.getContentLength" in store
assert "source.isCached(url, 0L, length)" in store
assert "MediaSourcePolicy.safeHttpUrl" in store
assert "MediaRequestContext." not in store and "MediaSniffer." not in store
assert before_enqueue.count("DownloadService.sendAddDownload(")==1
assert "rememberHeaders(context, url, safeHeaders, kind)" in before_enqueue
assert "pendingSaves.admit(id, SystemClock.elapsedRealtime())" in before_enqueue
assert "pendingSaves.release(id)" in before_enqueue
assert "@Synchronized" in store
assert "MediaOfflineDownloads.ReuseMode.IN_PROGRESS," in browser
assert '"已找到之前的下载任务，未再次下载"' in browser
pending = (src / "MediaPendingSaveGuard.kt").read_text(encoding="utf-8")
assert "MAX" not in pending or "maxPending" in pending
assert "recent.entries.removeAll" in pending
assert "fun claim(id: String, nowMs: Long): Boolean" in pending
assert "fun release(id: String)" in pending
assert "if (recent.size >= maxPending) return Admission.SATURATED" in pending
assert "if (recent.containsKey(id)) return Admission.DUPLICATE" in pending
assert "fun admit(id: String, nowMs: Long): Admission" in pending
assert "Admission.SATURATED -> return AddResult.THROTTLED" in store
assert "Admission.DUPLICATE -> return AddResult.ALREADY_DOWNLOADING" in store
assert "MediaOfflineDownloads.AddResult.THROTTLED -> {" in browser
assert "require(maxPending > 0)" in pending
assert "require(ttlMs > 0L)" in pending
assert (root/"android/app/src/test/kotlin/dev/omniflow/omniflow/MediaPendingSaveGuardTest.kt").exists()
for bootstrap in ("bootstrap.sh", "bootstrap.ps1"):
    assert "MediaPendingSaveGuard.kt" in (root/"scripts"/bootstrap).read_text(encoding="utf-8")
    assert "MediaPendingSaveGuardTest.kt" in (root/"scripts"/bootstrap).read_text(encoding="utf-8")

for token in (
    'MediaOfflineDownloads.reuseMode(this, candidate.url)',
    'MediaOfflineDownloads.ReuseMode.COMPLETED',
    'MediaOfflineDownloads.AddResult.ALREADY_COMPLETE',
    'MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING',
    'result == MediaOfflineDownloads.AddResult.ALREADY_COMPLETE',
    'putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, playCacheOnly)',
    'putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, useSavedCache)',
):
    assert token in browser,token
assert browser.index('val existing = runCatching {') < browser.index('requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS)')
assert "val useSavedCache = useOffline || matchedDownload" in browser
match = (src/"MediaSavedCandidateMatch.kt").read_text(encoding="utf-8")
assert "fun sameLocationDifferentQuery(current: String, saved: String)" in match
assert "first.origin == second.origin" in match and "first.path == second.path" in match
assert "first.query != second.query" in match
assert "仅同域名、同路径而签名参数不同" in browser
assert 'if (matches.isNotEmpty()) {' in browser
assert 'confirmNewMediaSave(candidate, pageTitle)' in browser
assert '"可能已保存过此视频"' in browser
assert '"仍要保存新链接"' in browser
assert '"查看已存版本"' in browser
assert "MediaOfflineDownloads.suggestCompletedByLocation(" in browser
# Candidate discovery must query the complete persisted index, not the first
# 100 UI rows. The UI list itself must select the latest 100, not the first 100.
assert "val cursor = index.getDownloads(Download.STATE_COMPLETED)" in store
assert "fun suggestCompletedByLocation(" in store
assert "private fun querySavedMedia(" in browser
assert "savedMediaWorker?.shutdownNow()" in browser
assert "showLikelySavedMatches(candidate, matches)" in browser
assert "getDownloads()" in store
assert "while (it.moveToNext())" in store
assert "recent.newestFirst()" in store
assert "return all(context).asSequence()" not in store
assert "merged.size < 100" not in store
for boot in ("bootstrap.sh", "bootstrap.ps1"):
    b = (root/"scripts"/boot).read_text(encoding="utf-8-sig")
    assert "MediaRecentItems.kt" in b and "MediaRecentItemsTest.kt" in b
assert (root/"native/android/test/MediaRecentItemsTest.kt").exists()

assert "MediaSavedCandidateMatch.sameLocationDifferentQuery(safe, existingUrl)" in store
assert "getDownloads(Download.STATE_COMPLETED)" in store
assert "if (savedKind.equals(kind, ignoreCase = true)) recent.offer(saved)" in store
assert "putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, true)" in browser
assert "查找旧签名的已存版本" in browser
assert (root/"android/app/src/test/kotlin/dev/omniflow/omniflow/MediaSavedCandidateMatchTest.kt").exists()
assert '"查看已保存媒体"' in browser
assert "4 -> startActivity(Intent(this, MediaDownloadsActivity::class.java))" in browser
# Player source selection now belongs to the real session owner, not the UI Activity.
assert "strictOffline = cacheOnly" in owner
assert "MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly)" in owner
assert "else if (cacheOnly)" in owner and "严格离线缓存不可用；未回退网络" in owner
assert "cacheSource.setUpstreamDataSourceFactory(null)" in store
assert "MediaOfflineDownloads" not in router
assert (root/"android/app/src/test/kotlin/dev/omniflow/omniflow/MediaSavedReuseTest.kt").exists()
for boot in ("bootstrap.sh", "bootstrap.ps1"):
    assert "MediaSavedReuseTest.kt" in (root/"scripts"/boot).read_text(encoding="utf-8")
print("PASS: identical existing media uses persistent cache; completed items are offline-only and never re-enqueued.")
