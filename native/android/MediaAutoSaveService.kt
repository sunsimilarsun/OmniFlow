package dev.omniflow.omniflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Owns queued export independently of the player and of a download service that has just become idle. */
class MediaAutoSaveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var finishedNormally = false
    private var destroyed = false
    private val refresh = object : Runnable {
        override fun run() {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification())
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, "媒体文件保存", NotificationManager.IMPORTANCE_LOW))
        }
        startForeground(NOTIFICATION, notification())
        MediaAutoSave.serviceStarted(this)
        handler.post(refresh)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        finishedNormally = false
        requestRun()
        return START_STICKY
    }

    internal fun requestRun() {
        if (destroyed) return
        MediaAutoSave.execute(applicationContext) {
            if (destroyed) return@execute
            // A Save pressed before cache completion retains this foreground owner. The download callback
            // wakes it directly, avoiding a new Android 12+ background foreground-service start.
            if (!MediaAutoSave.hasPending(this)) {
                finishedNormally = true
                handler.removeCallbacks(refresh)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        MediaAutoSave.deferForSystem(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(refresh)
        MediaAutoSave.serviceStopped(this)
        if (!finishedNormally) MediaAutoSave.interruptExecution()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val state = runCatching { MediaAutoSave.runningSnapshot(this) }.getOrNull()
        val open = PendingIntent.getActivity(this, NOTIFICATION, Intent(this, MediaDownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OmniFlow · 保存媒体文件")
            .setContentText(state?.message ?: "正在准备已安排的保存任务")
            .setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, state?.percent ?: 0, state?.percent == null).build()
    }

    companion object {
        private const val CHANNEL = "omniflow_media_auto_save"
        private const val NOTIFICATION = 4121
    }
}
