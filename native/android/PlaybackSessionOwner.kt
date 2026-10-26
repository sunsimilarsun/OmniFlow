package dev.omniflow.omniflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.Executors

/** One application-context Player per Activity session. No download mutation here. */
@OptIn(UnstableApi::class)
internal class PlaybackSessionOwner(context: Context, wantsPlay: Boolean = true) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "omniflow-player-prepare").apply { isDaemon = true } }
    private val generation = PlaybackGeneration()
    private val lifecycle = PlaybackLifecycle(wantsPlay)
    private var preparing = false
    private var syncingTransport = false
    private var failure = ""
    private var cacheLabel = ""
    private var prepareMessage = "准备播放…"
    var selection: MediaPlaylistStore.Item? = null
        private set
    var requestedOffline = false
        private set
    var strictOffline = false
        private set
    var onChanged: (() -> Unit)? = null
    val player: ExoPlayer = ExoPlayer.Builder(app).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        setHandleAudioBecomingNoisy(true)
    }
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { onChanged?.invoke() }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!syncingTransport && !preparing) lifecycle.wantsPlay = playWhenReady
        }
        override fun onPlayerError(error: PlaybackException) {
            val code = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            // Do not expose exception messages containing signed URLs or headers.
            failure = when (error.errorCode) {
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "音频或视频格式不受支持 · " + error.errorCodeName
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接失败 · " + error.errorCodeName
                else -> (if (code == null) "" else "HTTP $code · ") + error.errorCodeName
            }
            onChanged?.invoke()
        }
    }
    init { check(Looper.myLooper() == Looper.getMainLooper()); player.addListener(listener) }

    fun setVisible(visible: Boolean) { lifecycle.visible = visible; syncTransport() }
    fun setPip(active: Boolean) { lifecycle.inPip = active; syncTransport() }
    private fun syncTransport() {
        if (lifecycle.closed) return
        syncingTransport = true
        try { player.playWhenReady = lifecycle.mayPlay && !preparing && failure.isEmpty() }
        finally { syncingTransport = false }
    }
    fun select(item: MediaPlaylistStore.Item, offline: Boolean, cacheOnly: Boolean, positionMs: Long = 0L, speed: Float = 1f) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (lifecycle.closed) return
        val ticket = generation.next()
        selection = item; requestedOffline = offline || cacheOnly; strictOffline = cacheOnly
        preparing = true; failure = ""; prepareMessage = "正在准备播放资源…"; cacheLabel = ""
        syncingTransport = true
        try {
            player.stop(); player.clearMediaItems()
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(if (item.isAudio()) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            player.setPlaybackSpeed(PlaybackMath.speed(speed))
        }
        finally { syncingTransport = false }
        onChanged?.invoke()
        worker.execute {
            val result = runCatching {
                if (requestedOfflineFor(offline, cacheOnly))
                    MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly)
                else MediaPlaybackCache.mediaSourceFactory(app, item.headers())
            }
            main.post {
                if (!generation.accepts(ticket) || lifecycle.closed) return@post
                val factory = if (result.isSuccess) result.getOrThrow() else if (cacheOnly) {
                    preparing = false; failure = "严格离线缓存不可用；未回退网络"; onChanged?.invoke(); return@post
                } else {
                    // Preserve the existing explicit ordinary-play cache failure fallback.
                    DefaultMediaSourceFactory(app).setDataSourceFactory(DefaultHttpDataSource.Factory()
                        .setAllowCrossProtocolRedirects(false).setDefaultRequestProperties(item.headers()))
                }
                cacheLabel = when {
                    cacheOnly -> "严格离线 · 缺片将报错"
                    result.isFailure -> "缓存不可用 · 直接联网播放"
                    offline -> "复用保存缓存 · 缺失片段可能联网"
                    else -> "临时播放缓存"
                }
                val media = MediaItem.Builder().setMediaId(item.id).setUri(item.url).apply {
                    when (item.kind) {
                        "HLS" -> setMimeType(MimeTypes.APPLICATION_M3U8)
                        "DASH" -> setMimeType(MimeTypes.APPLICATION_MPD)
                    }
                }.build()
                try {
                    player.setMediaSource(factory.createMediaSource(media), positionMs.coerceAtLeast(0L))
                    player.prepare(); preparing = false; syncTransport()
                } catch (_: Exception) {
                    preparing = false; failure = "无法准备所选资源；未自动切换线路"; syncTransport()
                }
                onChanged?.invoke()
            }
        }
    }
    private fun requestedOfflineFor(offline: Boolean, cacheOnly: Boolean) = offline || cacheOnly
    fun toggleFromPip() { if (lifecycle.inPip && !lifecycle.closed) toggle() }
    fun toggle() {
        if (lifecycle.closed || preparing || failure.isNotEmpty()) return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekToDefaultPosition(); lifecycle.wantsPlay = true
        } else lifecycle.wantsPlay = !lifecycle.wantsPlay
        syncTransport(); onChanged?.invoke()
    }
    fun pause() {
        if (lifecycle.closed) return
        lifecycle.wantsPlay = false
        syncTransport(); onChanged?.invoke()
    }
    fun seek(delta: Long) { PlaybackMath.seek(player.currentPosition, delta, player.duration, player.isCurrentMediaItemSeekable)?.let(player::seekTo) }
    fun seekFraction(value: Int) {
        if (PlaybackMath.canSeek(player.duration, player.isCurrentMediaItemSeekable))
            PlaybackMath.fromSlider(value, player.duration)?.let(player::seekTo)
    }
    fun setSpeed(value: Float) { player.setPlaybackSpeed(PlaybackMath.speed(value)); onChanged?.invoke() }
    fun snapshot(): PlayerUiSnapshot {
        val size = player.videoSize
        return PlayerUiSnapshot(preparing, player.playbackState == Player.STATE_BUFFERING,
            player.isPlaying, lifecycle.wantsPlay, player.playbackState == Player.STATE_ENDED,
            player.currentPosition.coerceAtLeast(0), player.duration, player.isCurrentMediaItemSeekable,
            player.playbackParameters.speed,
            when {
                failure.isNotEmpty() -> "播放未完成"
                preparing -> prepareMessage
                player.playbackState == Player.STATE_BUFFERING -> "正在缓冲…"
                player.playbackState == Player.STATE_ENDED -> "播放结束"
                player.isPlaying -> "正在播放"
                player.playbackState == Player.STATE_READY -> if (lifecycle.wantsPlay) "等待播放条件／音频焦点" else "已暂停"
                else -> "准备播放…"
            }, failure, cacheLabel, size.width, size.height,
            player.mediaMetadata.title?.toString()?.take(160).orEmpty())
    }
    fun close() {
        if (lifecycle.closed) return
        lifecycle.closed = true; generation.close(); onChanged = null
        worker.shutdownNow(); main.removeCallbacksAndMessages(null)
        player.removeListener(listener); player.release()
    }
}
