package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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
        private const val STATE_POSITION = "omniflow.media.position"
    }

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var positionMs = 0L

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
            text = "准备播放 · 登录视频、DRM 或过期链接可能无法播放"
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
        val playback = ExoPlayer.Builder(this).build()
        player = playback
        view.player = playback
        playback.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                state.text = "播放失败：${error.errorCodeName}（可能需要登录或网站专属适配）"
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                state.text = when (playbackState) {
                    Player.STATE_BUFFERING -> "正在缓冲…"
                    Player.STATE_READY -> "正在播放 · ${kind.ifBlank { "媒体" }}"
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
        playback.playWhenReady = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_POSITION, player?.currentPosition ?: positionMs)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        // B3.1 has no MediaSessionService; never play invisible background media.
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        playerView?.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
