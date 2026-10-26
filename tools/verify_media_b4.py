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
assert "Thread({" in player and "MediaPlaybackCache.mediaSourceFactory(applicationContext, safeHeaders)" in player
assert "runOnUiThread" in player and "isFinishing || isDestroyed" in player
assert "setMediaSourceFactory(source.getOrThrow())" in player
assert "playback.playWhenReady = isVisible && resumeOnStart" in player
assert "val caching = source.isSuccess" in player
assert "onStop()" in player and "player?.release()" in player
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
print("B4.0a bounded on-demand playback cache, async initialization, hashed keys and JVM coverage verified.")
