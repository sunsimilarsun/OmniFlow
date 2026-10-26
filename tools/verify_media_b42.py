#!/usr/bin/env python3
"""B4.2 guard for storage watchdog, strict HLS scoping and aggregate network counters."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=root/"android/app/src/main/kotlin/dev/omniflow/omniflow"
store=(src/"MediaOfflineDownloads.kt").read_text(encoding="utf-8")
service=(src/"MediaDownloadService.kt").read_text(encoding="utf-8")
ui=(src/"MediaDownloadsActivity.kt").read_text(encoding="utf-8")
hls=(src/"MediaHlsScope.kt").read_text(encoding="utf-8")
net=(src/"MediaNetworkStats.kt").read_text(encoding="utf-8")
policy=(src/"MediaStoragePolicy.kt").read_text(encoding="utf-8")
router=(src/"RouterEntryActivity.kt").read_text(encoding="utf-8")
for name in ("MediaHlsScope", "MediaStoragePolicy", "MediaNetworkStats", "MediaOfflineDownloads"):
    assert name not in router, name

for feature in ("MAX_PARALLEL", "NoOpCacheEvictor()",
                "fun storageStopReason(context: Context)", "fun maxLibraryBytes(context: Context)",
                "fun setMaxLibraryBytes(context: Context, bytes: Long)",
                "fun freeBytes(context: Context)", "MediaStoragePolicy.stopReason(",
                "MediaHlsScope.scopeForManifest(safe)",
                "hlsScopeIndex(context).headersFor(url)",
                "hlsHeaderIndex = null",
                "MediaHlsHeaderIndex.Entry(scope, decodeHeaders(probeUrl, obj))",
                "MediaNetworkStats.Role.DOWNLOAD", "MediaNetworkStats.Role.PLAYER",
                "setCacheWriteDataSinkFactory(null)", "cacheSource.setUpstreamDataSourceFactory(null)"):
    assert feature in store, feature
assert "setTransferListener(MediaNetworkStats.listener(role))" in store
assert "setEventListener(object : CacheDataSource.EventListener" in store
assert "manager.setStopReason(it.request.id, reason)" in service
assert "guardHandler.post(checkStorage)" in service
assert "guardHandler.postDelayed(this, 1000L)" in service
assert "guardHandler.removeCallbacks(checkStorage)" in service
assert "setMaxLibraryBytes(" in ui and "chooseStorageLimit()" in ui
assert "MediaNetworkStats.snapshot()" in ui
assert "stopReason" in ui and "MediaStoragePolicy.label" in ui
assert "fun matches(scope: Scope, url: String)" in hls
assert 'uri.scheme.equals("https"' in hls
assert "scope.directory" in hls
assert "fun locationFor(url: String): Location?" in hls
assert "MediaHlsScope.locationFor(url)" in (root/"native/android/MediaHlsHeaderIndex.kt").read_text(encoding="utf-8")
# HLS conflict handling moved from MediaOfflineDownloads to MediaHlsHeaderIndex.
# Check the actual implementation instead of demanding a deleted old variable.
index_source = (root/"native/android/MediaHlsHeaderIndex.kt").read_text(encoding="utf-8")
assert "if (ambiguous) emptyMap() else selected ?: emptyMap()" in index_source
assert "sortedByDescending { it.scope.directory.length }" in index_source
assert "if (location.path.length <= directory.length ||" in index_source
assert "synchronized(this)" in store
assert "MediaHlsHeaderIndex.kt" in (root/"scripts/bootstrap.sh").read_text(encoding="utf-8")
assert "MediaHlsHeaderIndexTest.kt" in (root/"scripts/bootstrap.ps1").read_text(encoding="utf-8")
assert (root/"native/android/test/MediaHlsHeaderIndexTest.kt").is_file()
assert 'uri.rawPath.orEmpty().endsWith("/..")' in hls
assert 'uri.rawPath.orEmpty().endsWith("/.")' in hls
assert "AtomicLong()" in net and "URI" in net
assert "DEFAULT_MAX_BYTES" in policy and "MIN_FREE_BYTES" in policy
assert "LOW_SPACE" in policy and "LIBRARY_LIMIT" in policy

for name in ("MediaHlsScope", "MediaStoragePolicy", "MediaNetworkStats"):
    assert (root/f"android/app/src/test/kotlin/dev/omniflow/omniflow/{name}Test.kt").exists()
    for script in ("bootstrap.sh","bootstrap.ps1"):
        assert f"{name}.kt" in (root/"scripts"/script).read_text(encoding="utf-8")
print("B4.2: bounded persistent storage, safe directory scope, anonymous byte counters.")
