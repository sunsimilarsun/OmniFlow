#!/usr/bin/env python3
"""B4.0b guard for opt-in persistent downloads, isolation and private storage."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
main = root / "android/app/src/main"
src = main / "kotlin/dev/omniflow/omniflow"
ns = "{http://schemas.android.com/apk/res/android}"
app = ET.parse(main / "AndroidManifest.xml").getroot().find("application")
assert app is not None
activities = {item.get(ns + "name"): item for item in app.findall("activity")}
services = {item.get(ns + "name"): item for item in app.findall("service")}
assert activities[".MediaDownloadsActivity"].get(ns + "exported") == "false"
assert not activities[".MediaDownloadsActivity"].findall("intent-filter")
assert services[".MediaDownloadService"].get(ns + "exported") == "false"
assert services[".MediaDownloadService"].get(ns + "foregroundServiceType") == "dataSync"
manifest = (main / "AndroidManifest.xml").read_text(encoding="utf-8")
for permission in ("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "POST_NOTIFICATIONS"):
    assert 'android.permission.' + permission in manifest, permission

router = (src / "RouterEntryActivity.kt").read_text(encoding="utf-8")
for forbidden in ("MediaOfflineDownloads", "MediaDownloadService", "MediaDownloadsActivity"):
    assert forbidden not in router

store = (src / "MediaOfflineDownloads.kt").read_text(encoding="utf-8")
service = (src / "MediaDownloadService.kt").read_text(encoding="utf-8")
manager = (src / "MediaDownloadsActivity.kt").read_text(encoding="utf-8")
player = (src / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
player += (src / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
browser = (src / "BrowserActivity.kt").read_text(encoding="utf-8")
for required in ("NoOpCacheEvictor()", "File(app.filesDir, DIRECTORY)",
                 "DownloadManager(", "StandaloneDatabaseProvider(app)",
                 "sendAddDownload(", "sendSetStopReason(", "sendRemoveDownload(",
                 "source.index.getDownloads()", "fun stableId(url: String)"):
    assert required in store, required
assert "DownloadService(" in service and "Notification.Builder(" in service
assert "getForegroundNotification(" in service and "getScheduler()" in service
for required in ("MediaOfflineDownloads.listSource(this)", "MediaOfflineDownloads.scanList(source)",
                 "MediaOfflineDownloads.pause(",
                 "MediaOfflineDownloads.resume(", "MediaOfflineDownloads.remove(",
                 "EXTRA_USE_OFFLINE"):
    assert required in manager, required
assert "MediaOfflineDownloads.mediaSourceFactory" in player
assert "MediaPlaybackCache.mediaSourceFactory" in player
# R6: Browser initiates a user-approved capability handoff, not a Media3 write.
for required in ("confirmMediaSave(", "openMediaPlayer(",
                 "FeatureEntryPoints.MEDIA_PLAYER_ACTIVITY", "mediaReady()"):
    assert required in browser, required
for forbidden in ("MediaOfflineDownloads.enqueue(", "MediaDownloadsActivity",
                  "MediaPlayerActivity::class.java"):
    assert forbidden not in browser, forbidden
# Media alone owns confirmation, notification permission and persistent enqueue.
for required in ("requestPermissions(", "MediaOfflineDownloads.enqueue(",
                 "MediaDownloadsActivity::class.java"):
    assert required in player, required
assert "NoOpCacheEvictor()" not in (src / "MediaPlaybackCache.kt").read_text(encoding="utf-8")
assert 'candidate.safeHeaders' in browser
assert '"omniflow.media.safeReferer"' in browser
assert 'MediaOfflineDownloads.enqueue(' not in browser
assert 'mediaSourceFactory(app, cacheOnly)' in player
assert 'mediaSourceFactory(app, item.headers())' in player
assert 'ResolvingDataSource.Factory' in store
assert 'rememberHeaders(context, url, safeHeaders, kind)' in store
assert 'dataSpec.withRequestHeaders' in store
assert 'headerPrefs(context).edit().remove(id)' in store
assert 'MIN_FREE_BYTES' in (src / 'MediaStoragePolicy.kt').read_text(encoding="utf-8")
start = browser.index("private fun showMediaList(")
end = browser.index("private fun confirmExternalMediaPlayer(", start)
panel = browser[start:end]
assert ".setCustomTitle(mediaHeader)" in panel and ".setItems(labels)" in panel
assert ".setMessage(" not in panel, "Never hide the media list again"

assert (root / "android/app/src/test/kotlin/dev/omniflow/omniflow/MediaOfflineDownloadsTest.kt").exists()
print("B4.0b: private offline index/cache, explicit save, notification gate, paused tasks and play verified.")
