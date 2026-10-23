#!/usr/bin/env python3
"""M0/M1 safety regression: strict offline only after COMPLETED and no network fallback."""
from pathlib import Path

root=Path(__file__).resolve().parents[1]
kotlin=root/"android/app/src/main/kotlin/dev/omniflow/omniflow"
player=(kotlin/"MediaPlayerActivity.kt").read_text(encoding="utf-8")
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
assert 'val cacheOnly = useOffline &&' in player
assert "MediaOfflineDownloads.mediaSourceFactory(applicationContext, cacheOnly)" in player
assert "else if (cacheOnly)" in player
assert "严格离线播放失败：无法读取已保存缓存" in player
assert "return@runOnUiThread" in player[player.index("else if (cacheOnly)"):player.index("else if (cacheOnly)")+420]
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
