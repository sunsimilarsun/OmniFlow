#!/usr/bin/env python3
"""B4.1: download progress is the real Media3 task, independent from Player."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
generated = root / "android/app/src/main/kotlin/dev/omniflow/omniflow"
router = (generated / "RouterEntryActivity.kt").read_text(encoding="utf-8")
player = (generated / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
store = (generated / "MediaOfflineDownloads.kt").read_text(encoding="utf-8")
notification = (generated / "MediaDownloadService.kt").read_text(encoding="utf-8")
presentation = (generated / "MediaDownloadPresentation.kt").read_text(encoding="utf-8")
downloads = (generated / "MediaDownloadsActivity.kt").read_text(encoding="utf-8")

for forbidden in ("MediaDownloadPresentation", "MediaOfflineDownloads",
                  "MediaDownloadService", "DownloadManager"):
    assert forbidden not in router, forbidden

for required in ("MediaOfflineDownloads.status(this, trackedDownloadUrl)",
                 "MediaDownloadPresentation.percentLabel(task.percentDownloaded)",
                 "MediaDownloadPresentation.humanBytes(task.bytesDownloaded)",
                 "MediaDownloadPresentation.speedLabel(speed)",
                 "MediaOfflineDownloads.pause(this, task.request.id)",
                 "MediaOfflineDownloads.resume(this, task.request.id)",
                 "MediaOfflineDownloads.retry(this, task.request)",
                 "text = \"退出播放，继续下载\"", "setOnClickListener { finish() }",
                 "downloadHandler.removeCallbacks(updateDownload)"):
    assert required in player, required
assert "bufferedPercentage" not in player, "Player buffer must not masquerade as download"
assert "MediaOfflineDownloads.pause(" not in player[player.index("override fun onStop()"):], (
    "Leaving the player must not pause persistent download"
)
assert "MediaOfflineDownloads.remove(" not in player

for required in ("active.currentDownloads.firstOrNull", "downloadIndex.getDownload(id)",
                 "manager.currentDownloads.toList()",
                 "source.activeDownloads.associateBy { it.request.id }",
                 "if (item.request.id !in active)"):
    assert required in store, required

for required in ("getForegroundNotification(", "setProgress(100,",
                 "PendingIntent.getActivity(", "MediaDownloadsActivity::class.java",
                 "FLAG_IMMUTABLE", "setVisibility(Notification.VISIBILITY_PRIVATE)"):
    assert required in notification, required
assert "single.percentDownloaded" in notification
assert "Download.STATE_STOPPED" in presentation
assert "percent.takeIf" in presentation
assert "MediaOfflineDownloads.listSource(this)" in downloads
assert "MediaOfflineDownloads.scanList(source)" in downloads

test = root / "android/app/src/test/kotlin/dev/omniflow/omniflow/MediaDownloadPresentationTest.kt"
assert test.is_file(), "JVM coverage missing"
print("B4.1: real download status, explicit pause/resume, exit without cancel, private notification.")
