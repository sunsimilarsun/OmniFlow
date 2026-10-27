#!/usr/bin/env python3
"""B4.0a guard: lazy bounded transient cache; persistent download is not claimed."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
native = root / "android/app/src/main/kotlin/dev/omniflow/omniflow"
router = (native / "RouterEntryActivity.kt").read_text(encoding="utf-8")
assert "MediaPlaybackCache" not in router
assert "SimpleCache" not in router
assert "CacheDataSource" not in router

player = (native / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
cache = (native / "MediaPlaybackCache.kt").read_text(encoding="utf-8")
owner = (native / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
service = (native / "MediaPlaybackService.kt").read_text(encoding="utf-8")
policy = (native / "PlaybackUiState.kt").read_text(encoding="utf-8")
assert "worker.execute" in owner and "MediaPlaybackCache.mediaSourceFactory(app, item.headers())" in owner
assert "main.post" in owner and "generation.accepts(ticket)" in owner
assert "player.setMediaSource(factory.createMediaSource(media)" in owner
assert "wantsPlay && !preparing && failure.isEmpty()" in owner
assert "else if (cacheOnly)" in owner and "未回退网络" in owner
assert "!closed && (visible || inPip) && wantsPlay" in policy  # legacy pure policy remains tested
assert "class MediaPlaybackService : MediaSessionService()" in service
assert "PlaybackSessionOwner(applicationContext" in service
stop = player[player.index("override fun onStop()"):]
assert "current?.isAudio()!=true" in stop and "owner.pause()" in stop
assert "owner.setVisible(false)" not in stop and "owner.setPip(false)" not in stop
assert "player.release()" in owner and "owner.close()" in service
assert "128L * 1024 * 1024" in cache
assert "LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)" in cache
assert "CacheDataSource.Factory()" in cache
assert "setUpstreamDataSourceFactory(upstream)" in cache
assert "setCacheKeyFactory(CacheKeyFactory" in cache
assert "MessageDigest.getInstance(\"SHA-256\")" in cache
assert "NoOpCacheEvictor" not in cache
assert "DownloadManager(" not in cache and "DownloadService" not in cache

gradle = (root / "android/app/build.gradle.kts").read_text(encoding="utf-8")
for artifact in ("media3-datasource", "media3-database"):
    assert f"androidx.media3:{artifact}:1.9.4" in gradle, artifact
assert (root / "android/app/src/test/kotlin/dev/omniflow/omniflow/MediaPlaybackCacheTest.kt").exists()
print("B4.0a/MEDIA-A2 bounded cache, strict offline path and service-owned background lifecycle verified.")
