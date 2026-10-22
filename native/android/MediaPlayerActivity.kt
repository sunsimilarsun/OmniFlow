package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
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

/**
 * B3.1 user-initiated playback. Only internal, explicit Intent can launch it.
 * No WebView, crawler, DRM bypass, cookies or persistent download workers.
 */
class MediaPlayerActivity : Activity() {
    companion object {
        const val EXTRA_URL = "omniflow.media.url"
        const val EXTRA_KIND = "omniflow.media.kind"
        const val EXTRA_TITLE = "omniflow.media.title"
        const val EXTRA_REFERER = "omniflow.media.safeReferer"
        const val EXTRA_USER_AGENT = "omniflow.media.safeUserAgent"
        const val EXTRA_USE_OFFLINE = "omniflow.media.useOffline"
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
            text = "准备播放缓存（最多 128 MiB，旧数据自动淘汰）"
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
                if (useOffline) MediaOfflineDownloads.mediaSourceFactory(applicationContext)
                else MediaPlaybackCache.mediaSourceFactory(applicationContext, safeHeaders)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val playback = if (source.isSuccess) {
                    ExoPlayer.Builder(this)
                        .setMediaSourceFactory(source.getOrThrow())
                        .build()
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
                        (if (caching && useOffline) " · 保存缓存" else if (caching) " · 临时缓存" else " · 无缓存")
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
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_POSITION, player?.currentPosition ?: positionMs)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        isVisible = false
        // No background audio service yet; preserve manual pause state.
        player?.let { resumeOnStart = it.playWhenReady; it.pause() }
        super.onStop()
    }

    override fun onDestroy() {
        playerView?.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
