package dev.omniflow.omniflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.scheduler.PlatformScheduler

/**
 * User-initiated downloads only. No auto-start from Router or boot receiver.
 * A running foreground download can continue after leaving the media player.
 */
@OptIn(UnstableApi::class)
class MediaDownloadService : DownloadService(
    NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL
) {
    private val guardHandler = Handler(Looper.getMainLooper())
    private var guardActive = false
    private var storageCheckInFlight = false
    private val checkStorage = object : Runnable {
        override fun run() {
            if (!guardActive || storageCheckInFlight) return
            storageCheckInFlight = true
            MediaOfflineDownloads.inspectStorageAsync(applicationContext) { reason ->
                storageCheckInFlight = false
                if (!guardActive) return@inspectStorageAsync
                try {
                    val manager = getDownloadManager()
                    if (reason != 0) {
                        // Inspect the CURRENT state after IO; do not overwrite a pause made
                        // while a previous storage measurement was in flight.
                        manager.currentDownloads.filter {
                            it.stopReason == Download.STOP_REASON_NONE &&
                                (it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED)
                        }.forEach { MediaOfflineDownloads.stopForCondition(it.request.id, reason) }
                    }
                } catch (_: Exception) {
                    Log.e("OmniFlowDownloads", "Cannot enforce download storage guard")
                }
                guardHandler.postDelayed(this, 1000L)
            }
        }
    }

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
        guardActive = true
        // Enforce limits immediately on foreground-service start; don't grant
        // an unrestricted first 2.5 seconds of download activity.
        guardHandler.post(checkStorage)
    }

    /** Android 15+ dataSync budget expiration: persist stops; do not impersonate mediaPlayback. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        guardActive = false
        guardHandler.removeCallbacks(checkStorage)
        val manager = getDownloadManager()
        manager.currentDownloads.filter {
            it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED
        }.forEach { MediaOfflineDownloads.stopForCondition(it.request.id, MediaStoragePolicy.SYSTEM_TIMEOUT) }
        manager.pauseDownloads()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        guardActive = false
        guardHandler.removeCallbacks(checkStorage)
        super.onDestroy()
    }

    override fun getDownloadManager(): DownloadManager =
        MediaOfflineDownloads.getManager(applicationContext)

    // Schedule unmet network requirements through Android JobScheduler.
    // Explicit user pauses and low-space stops are never auto-cleared.
    // Android may defer/restrict jobs or foreground starts; not a boot guarantee.
    override fun getScheduler(): Scheduler = PlatformScheduler(applicationContext, 4110)

    override fun getForegroundNotification(
        downloads: MutableList<Download>, notMetRequirements: Int
    ): Notification {
        val active = downloads.count {
            it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED
        }
        val single = downloads.singleOrNull()
        val percent = single?.let { MediaDownloadPresentation.percentLabel(it.percentDownloaded) }
        val saved = single?.let { MediaDownloadPresentation.humanBytes(it.bytesDownloaded) }
        val pausedForSpace = downloads.firstOrNull {
            it.state == Download.STATE_STOPPED &&
                it.stopReason in listOf(MediaStoragePolicy.LOW_SPACE,
                    MediaStoragePolicy.LIBRARY_LIMIT,
                    MediaStoragePolicy.STORAGE_CHECK_FAILED)
        }
        val message = when {
            pausedForSpace != null -> MediaStoragePolicy.label(pausedForSpace.stopReason)
            notMetRequirements != 0 -> "网络条件不足，任务等待恢复"
            single != null -> buildString {
                append(MediaDownloadPresentation.stateLabel(single.state))
                if (percent != null) append(" · ").append(percent)
                if (saved != null) append(" · ").append(saved)
            }
            else -> "进行中 $active 项 · 打开下载管理查看详情"
        }
        val openDownloads = Intent(this, MediaDownloadsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            this, NOTIFICATION_ID, openDownloads,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OmniFlow 媒体下载")
            .setContentText(message)
            .setContentIntent(pending)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (single != null && percent != null) {
            builder.setProgress(100, single.percentDownloaded.toInt().coerceIn(0, 100), false)
        } else if (active > 0) {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }
}
