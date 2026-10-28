#!/usr/bin/env python3
"""M0/M1 safety regression: strict offline only after COMPLETED and no network fallback."""
from pathlib import Path

root=Path(__file__).resolve().parents[1]
kotlin=root/"android/app/src/main/kotlin/dev/omniflow/omniflow"
player=(kotlin/"MediaPlayerActivity.kt").read_text(encoding="utf-8")
owner=(kotlin/"PlaybackSessionOwner.kt").read_text(encoding="utf-8")
store=(kotlin/"MediaOfflineDownloads.kt").read_text(encoding="utf-8")
downloads=(kotlin/"MediaDownloadsActivity.kt").read_text(encoding="utf-8")
policy=(kotlin/"MediaOfflinePolicy.kt").read_text(encoding="utf-8")
browser=(kotlin/"BrowserActivity.kt").read_text(encoding="utf-8")
router=(kotlin/"RouterEntryActivity.kt").read_text(encoding="utf-8")

assert "fun canPlayCacheOnly(state: Int): Boolean = state == Download.STATE_COMPLETED" in policy
assert "MediaOfflinePolicy.canPlayCacheOnly(item.state)" in downloads
assert "putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY" in downloads
assert "putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, true)" in downloads
assert 'const val EXTRA_CACHE_ONLY = "omniflow.media.cacheOnly"' in player
# Cache-only refusal and no-network fallback moved into PlaybackSessionOwner.
assert "val strict=requestedStrict||reuse==MediaOfflineDownloads.ReuseMode.COMPLETED" in player
assert "owner.select(item,offline,strict" in player
assert "strictOffline = cacheOnly" in owner
assert "MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly)" in owner
assert "else if (cacheOnly)" in owner
strict = owner[owner.index("else if (cacheOnly)"):owner.index("else if (cacheOnly)") + 230]
assert "严格离线缓存不可用；未回退网络" in strict
assert "return@post" in strict
assert "DefaultMediaSourceFactory(app)" not in strict, "Strict offline must not fall back to network"
assert "fun mediaSourceFactory(" in store
assert "cacheOnly: Boolean = false" in store
assert ".setCacheWriteDataSinkFactory(null)" in store
assert "cacheSource.setUpstreamDataSourceFactory(null)" in store
assert "networkFactory(context, MediaNetworkStats.Role.PLAYER)" in store
assert "MediaOfflinePolicy" not in router
assert "MediaOfflinePolicy" not in browser
assert "MediaOfflineDownloads" not in router
assert "MediaOfflinePolicyTest.kt" in (root/"scripts/bootstrap.sh").read_text(encoding="utf-8")
assert "MediaOfflinePolicyTest.kt" in (root/"scripts/bootstrap.ps1").read_text(encoding="utf-8")
assert (root/"android/app/src/test/kotlin/dev/omniflow/omniflow/MediaOfflinePolicyTest.kt").exists()
print("M0 offline: completed-only, cache-only network failure, no player write races.")
