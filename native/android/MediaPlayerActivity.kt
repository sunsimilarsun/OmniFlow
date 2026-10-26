package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ProgressBar
import android.widget.Toast
import android.content.Intent
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download

/**
 * B3.1 user-initiated playback. Only internal, explicit Intent can launch it.
 * No WebView, crawler, DRM bypass, cookies or persistent download workers.
 */
@OptIn(UnstableApi::class)
class MediaPlayerActivity : Activity() {
    companion object {
        const val EXTRA_URL = "omniflow.media.url"
        const val EXTRA_KIND = "omniflow.media.kind"
        const val EXTRA_TITLE = "omniflow.media.title"
        const val EXTRA_REFERER = "omniflow.media.safeReferer"
        const val EXTRA_USER_AGENT = "omniflow.media.safeUserAgent"
        const val EXTRA_USE_OFFLINE = "omniflow.media.useOffline"
        const val EXTRA_CACHE_ONLY = "omniflow.media.cacheOnly"
        const val EXTRA_MEDIA_ERROR = "omniflow.media.error"
        const val RESULT_TRY_OTHER = Activity.RESULT_FIRST_USER
        private const val STATE_POSITION = "omniflow.media.position"
    }

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var positionMs = 0L
    private var isVisible = false
    private var resumeOnStart = true
    private var lastMediaError = ""
    private var offlineMode = false
    private var trackedDownloadUrl = ""
    private var lastDownload: Download? = null
    private var lastDownloadedBytes = -1L
    private var lastSampleTimeMs = 0L
    private var downloadStatus: TextView? = null
    private var downloadProgress: ProgressBar? = null
    private var downloadToggle: TextView? = null
    private val downloadHandler = Handler(Looper.getMainLooper())
    private val updateDownload = object : Runnable {
        override fun run() {
            if (!isVisible || !offlineMode) return
            refreshDownloadStatus()
            downloadHandler.postDelayed(this, 1800L)
        }
    }

    /** Player pause/finish must never stop the independent DownloadService. */
    private fun refreshDownloadStatus() {
        val status = downloadStatus ?: return
        val progress = downloadProgress ?: return
        val button = downloadToggle ?: return
        val task = try {
            MediaOfflineDownloads.status(this, trackedDownloadUrl)
        } catch (error: Exception) {
            status.text = "读取保存进度失败，可进入下载管理重试"
            button.visibility = View.GONE
            return
        }
        lastDownload = task
        if (task == null) {
            status.text = "正在等待保存任务创建…"
            progress.isIndeterminate = true
            button.visibility = View.GONE
            return
        }
        val now = SystemClock.elapsedRealtime()
        val speed = if (lastSampleTimeMs > 0 && now > lastSampleTimeMs &&
            task.bytesDownloaded >= lastDownloadedBytes && lastDownloadedBytes >= 0 &&
            task.state == Download.STATE_DOWNLOADING) {
            (task.bytesDownloaded - lastDownloadedBytes) * 1000L /
                (now - lastSampleTimeMs).coerceAtLeast(1L)
        } else 0L
        lastDownloadedBytes = task.bytesDownloaded
        lastSampleTimeMs = now
        val percent = MediaDownloadPresentation.percentLabel(task.percentDownloaded)
        val size = MediaDownloadPresentation.humanBytes(task.bytesDownloaded)
        val rate = MediaDownloadPresentation.speedLabel(speed)
        status.text = buildString {
            append(if (task.state == Download.STATE_STOPPED)
                MediaStoragePolicy.label(task.stopReason)
            else MediaDownloadPresentation.stateLabel(task.state))
            if (percent != null) append(" · ").append(percent)
            append(" · 已保存 ").append(size)
            if (rate != null) append(" · ").append(rate)
        }
        if (percent != null) {
            progress.isIndeterminate = false
            progress.progress = task.percentDownloaded.toInt().coerceIn(0, 100)
        } else {
            progress.isIndeterminate = task.state == Download.STATE_DOWNLOADING ||
                task.state == Download.STATE_QUEUED
            if (!progress.isIndeterminate) progress.progress = 0
        }
        button.visibility = when (task.state) {
            Download.STATE_COMPLETED, Download.STATE_REMOVING -> View.GONE
            else -> View.VISIBLE
        }
        button.text = when (task.state) {
            Download.STATE_STOPPED -> "继续下载"
            Download.STATE_FAILED -> "重试下载"
            else -> "暂停下载"
        }
    }

    private fun toggleDownload() {
        val task = lastDownload ?: return
        try {
            when (task.state) {
                Download.STATE_STOPPED ->
                    MediaOfflineDownloads.resume(this, task.request.id)
                Download.STATE_FAILED ->
                    MediaOfflineDownloads.retry(this, task.request)
                Download.STATE_DOWNLOADING, Download.STATE_QUEUED,
                Download.STATE_RESTARTING ->
                    MediaOfflineDownloads.pause(this, task.request.id)
                else -> return
            }
            downloadHandler.postDelayed({ if (isVisible) refreshDownloadStatus() }, 500L)
        } catch (error: Exception) {
            Toast.makeText(this, "下载操作失败：${error.message ?: "未知错误"}",
                Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent?.getStringExtra(EXTRA_URL).orEmpty()
        val safe = MediaSniffer.safeHttpUrl(raw)
        if (safe == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        positionMs = savedInstanceState?.getLong(STATE_POSITION) ?: 0L
        val kind = intent?.getStringExtra(EXTRA_KIND).orEmpty()
        val useOffline = intent?.getBooleanExtra(EXTRA_USE_OFFLINE, false) == true
        // Only the DownloadIndex's COMPLETED state can authorize cache-only mode.
        val cacheOnly = useOffline &&
            intent?.getBooleanExtra(EXTRA_CACHE_ONLY, false) == true
        offlineMode = useOffline
        trackedDownloadUrl = safe
        val providedReferer = intent?.getStringExtra(EXTRA_REFERER).orEmpty()
        val safeHeaders = MediaRequestContext.forCandidate(
            providedReferer, safe, mapOf("Referer" to providedReferer),
            intent?.getStringExtra(EXTRA_USER_AGENT).orEmpty()
        )
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().take(120)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(12, 16, 18))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = TextView(this).apply {
            text = "← 返回网页"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(18, 20, 20, 20)
            setOnClickListener { finish() }
        }
        top.addView(back)
        top.addView(TextView(this).apply {
            text = title.ifBlank { "OmniFlow 播放器" }
            textSize = 14f
            maxLines = 1
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        layout.addView(top)

        val view = PlayerView(this).apply {
            useController = true
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
        }
        playerView = view
        layout.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val state = TextView(this).apply {
            text = when {
                cacheOnly -> "严格离线播放：只读取已保存的媒体缓存，不使用网络"
                useOffline -> "正在准备持久媒体缓存；缺失片段可能联网"
                else -> "准备临时播放缓存（最多 128 MiB）"
            }
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(14, 12, 10, 12)
            maxLines = 2
        }
        footer.addView(state, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val speed = TextView(this).apply {
            text = "1.0×"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(20, 12, 20, 12)
        }
        footer.addView(speed)
        val alternate = TextView(this).apply {
            text = "尝试其他资源"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(16, 12, 16, 12)
            visibility = View.GONE
            setOnClickListener {
                setResult(RESULT_TRY_OTHER, Intent().apply {
                    putExtra(EXTRA_MEDIA_ERROR, lastMediaError)
                })
                finish()
            }
        }
        footer.addView(alternate)
        layout.addView(footer)
        if (useOffline) {
            val density = resources.displayMetrics.density
            fun px(v: Int) = (v * density + 0.5f).toInt()
            val downloadPanel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(9), px(12), px(12))
                setBackgroundColor(Color.rgb(27, 35, 38))
            }
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val statusText = TextView(this).apply {
                text = "正在读取保存进度…"
                textSize = 12f
                setTextColor(Color.WHITE)
                maxLines = 2
            }
            downloadStatus = statusText
            controls.addView(statusText, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            val toggle = TextView(this).apply {
                text = "暂停下载"
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(px(9), px(8), px(9), px(8))
                visibility = View.GONE
                setOnClickListener { toggleDownload() }
            }
            downloadToggle = toggle
            controls.addView(toggle)
            downloadPanel.addView(controls)
            val bar = ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = true
            }
            downloadProgress = bar
            downloadPanel.addView(bar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(6)
            ))
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(TextView(this).apply {
                text = "下载管理"
                setTextColor(Color.LTGRAY)
                setPadding(px(8), px(10), px(8), px(10))
                setOnClickListener {
                    startActivity(Intent(this@MediaPlayerActivity,
                        MediaDownloadsActivity::class.java))
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            actions.addView(TextView(this).apply {
                text = "退出播放，继续下载"
                setTextColor(Color.WHITE)
                setPadding(px(9), px(10), px(8), px(10))
                setOnClickListener { finish() } // No pause/remove download command.
            })
            downloadPanel.addView(actions)
            layout.addView(downloadPanel)
        }
        setContentView(layout)

        val media = MediaItem.Builder()
            .setUri(safe)
            .apply {
                when (kind) {
                    "HLS" -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    "DASH" -> setMimeType(MimeTypes.APPLICATION_MPD)
                }
            }.build()
        // Cache initialization reads disk. Do not block the first player frame.
        Thread({
            val source = runCatching {
                if (useOffline) MediaOfflineDownloads.mediaSourceFactory(applicationContext, cacheOnly)
                else MediaPlaybackCache.mediaSourceFactory(applicationContext, safeHeaders)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val playback = if (source.isSuccess) {
                    ExoPlayer.Builder(this)
                        .setMediaSourceFactory(source.getOrThrow())
                        .build()
                } else if (cacheOnly) {
                    // Do not fall back to online playback when the user selected
                    // an explicitly completed download. Fail visibly instead.
                    state.text = "严格离线播放失败：无法读取已保存缓存"
                    alternate.visibility = View.VISIBLE
                    lastMediaError = "离线缓存不可用"
                    return@runOnUiThread
                } else {
                    // A broken/full cache must not prevent an otherwise playable
                    // public media resource. State the fallback visibly.
                    state.text = "播放缓存不可用，将直接在线播放"
                    if (safeHeaders.isEmpty()) {
                        ExoPlayer.Builder(this).build()
                    } else {
                        ExoPlayer.Builder(this)
                            .setMediaSourceFactory(
                                DefaultMediaSourceFactory(this).setDataSourceFactory(
                                    DefaultHttpDataSource.Factory()
                                        .setDefaultRequestProperties(safeHeaders)
                                )
                            ).build()
                    }
                }
                val caching = source.isSuccess
                player = playback
                view.player = playback
                playback.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val httpStatus = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
                lastMediaError = if (httpStatus != null)
                    "HTTP $httpStatus · ${error.errorCodeName}"
                else "媒体错误 · ${error.errorCodeName}"
                state.text = "播放失败：$lastMediaError。可返回网页尝试其它来源"
                alternate.visibility = View.VISIBLE
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                state.text = when (playbackState) {
                    Player.STATE_BUFFERING -> "正在缓冲…"
                    Player.STATE_READY -> "正在播放 · ${kind.ifBlank { "媒体" }}" +
                        (if (cacheOnly) " · 严格离线" else if (caching && useOffline)
                            " · 保存缓存" else if (caching) " · 临时缓存" else " · 无缓存")
                    Player.STATE_ENDED -> "播放结束"
                    else -> "正在准备播放器"
                }
            }
        })
        speed.setOnClickListener {
            val next = when (playback.playbackParameters.speed) {
                1f -> 1.25f
                1.25f -> 1.5f
                1.5f -> 2f
                else -> 1f
            }
            playback.setPlaybackSpeed(next)
            speed.text = "${next}×"
        }
                playback.setMediaItem(media)
                playback.prepare()
                if (positionMs > 0) playback.seekTo(positionMs)
                playback.playWhenReady = isVisible && resumeOnStart
            }
        }, "omniflow-media-cache-init").start()
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
        if (resumeOnStart) player?.playWhenReady = true
        if (offlineMode) {
            downloadHandler.removeCallbacks(updateDownload)
            updateDownload.run()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_POSITION, player?.currentPosition ?: positionMs)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        isVisible = false
        downloadHandler.removeCallbacks(updateDownload)
        // No background audio service yet; preserve manual pause state.
        player?.let { resumeOnStart = it.playWhenReady; it.pause() }
        super.onStop()
    }

    override fun onDestroy() {
        downloadHandler.removeCallbacksAndMessages(null)
        playerView?.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
