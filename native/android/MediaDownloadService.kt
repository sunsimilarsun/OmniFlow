package dev.omniflow.omniflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler

/**
 * User-initiated downloads only. No auto-start from Router or boot receiver.
 * A running foreground download can continue after leaving the media player.
 */
@OptIn(UnstableApi::class)
class MediaDownloadService : DownloadService(
    NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL
) {
    companion object {
        const val CHANNEL_ID = "omniflow_media_downloads"
        private const val NOTIFICATION_ID = 4107
    }

    override fun onCreate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "OmniFlow 媒体下载", NotificationManager.IMPORTANCE_LOW
            ))
        }
        super.onCreate()
    }

    override fun getDownloadManager(): DownloadManager =
        MediaOfflineDownloads.getManager(applicationContext)

    // No auto-restart scheduler in B4.0b: on next explicit access pending
    // tasks remain in the persisted index, and can be resumed by the user.
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: MutableList<Download>, notMetRequirements: Int
    ): Notification {
        val active = downloads.count {
            it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED
        }
        val message = if (notMetRequirements != 0) "网络条件不足，任务等待恢复"
            else "进行中 $active 项 · 可返回 OmniFlow 管理下载"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OmniFlow 媒体下载")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
