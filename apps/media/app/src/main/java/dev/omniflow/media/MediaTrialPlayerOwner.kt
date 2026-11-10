package dev.omniflow.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy

/** Foreground playback lifetime is independent of the persistent complete-cache task. */
@OptIn(UnstableApi::class)
internal class MediaTrialPlayerOwner(
    private val context: Context,
    private val request: MediaTrialPlaybackContract.Request,
    private val changed: () -> Unit,
    private val createEngine: EngineFactory = defaultEngineFactory()
) : AutoCloseable {
    interface Events {
        fun playing()
        fun ended()
        fun failed(reason: String)
        fun pausedByUser()
    }
    interface Engine : AutoCloseable {
        val player: Player?
        val position: Long
        fun prepare(position: Long)
    }
    fun interface EngineFactory { fun create(context: Context, candidate: MediaTrialPlaybackContract.Candidate, events: Events): Engine }
    val state = MediaTrialPlaybackState(request.candidates.size)
    val candidate: MediaTrialPlaybackContract.Candidate get() = request.candidates[state.index.coerceAtLeast(0)]
    private val main = Handler(Looper.getMainLooper())
    private var engine: Engine? = null
    private var timeout: Runnable? = null
    private var resumePosition = 0L
    private var closed = false
    val player: Player? get() = engine?.player
    fun begin() { state.begin()?.let { load(it, 0L) } }
    fun resume() { state.resume()?.let { load(it, resumePosition) } }
    fun pause() {
        if (!state.pause()) return
        resumePosition = engine?.position?.coerceAtLeast(0L) ?: 0L
        cancelTimeout()
        engine?.close(); engine = null
        changed()
    }
    private fun load(epoch: Long, position: Long) {
        if (closed || state.epoch != epoch || state.phase !in setOf(MediaTrialPlaybackState.Phase.PREPARING, MediaTrialPlaybackState.Phase.PLAYING)) return
        cancelTimeout()
        engine?.close(); engine = null
        changed()
        val events = object : Events {
            override fun playing() {
                if (state.playing(epoch)) { cancelTimeout(); changed() }
            }
            override fun ended() {
                if (state.epoch != epoch || closed) return
                val next = state.ended(epoch)
                cancelTimeout()
                if (next != null) main.post { load(next, 0L) } else changed()
            }
            override fun failed(reason: String) = failure(epoch, reason)
            override fun pausedByUser() {
                if (state.epoch == epoch && !closed) pause()
            }
        }
        try {
            engine = createEngine.create(context.applicationContext, candidate, events)
            changed()
            engine?.prepare(position)
            if (!state.started && state.epoch == epoch && state.phase == MediaTrialPlaybackState.Phase.PREPARING) {
                timeout = Runnable { failure(epoch, "prepare_timeout") }.also { main.postDelayed(it, PREPARE_TIMEOUT_MS) }
            }
        } catch (_: RuntimeException) { failure(epoch, "playback_unavailable") }
    }
    private fun failure(epoch: Long, reason: String) {
        if (closed || state.epoch != epoch || state.phase !in setOf(MediaTrialPlaybackState.Phase.PREPARING, MediaTrialPlaybackState.Phase.PLAYING)) return
        val next = state.failed(epoch, reason)
        cancelTimeout()
        engine?.close(); engine = null
        changed()
        if (next != null) main.post { load(next, 0L) }
    }
    private fun cancelTimeout() { timeout?.let(main::removeCallbacks); timeout = null }
    override fun close() {
        if (closed) return
        closed = true; state.close(); cancelTimeout(); main.removeCallbacksAndMessages(null)
        engine?.close(); engine = null
    }
    fun message(): String {
        val attempt = "候选 ${state.index.coerceAtLeast(0) + 1}/${state.count}"
        return when (state.phase) {
            MediaTrialPlaybackState.Phase.IDLE, MediaTrialPlaybackState.Phase.PREPARING -> "$attempt · 正在试播，失败后尝试所选下一项"
            MediaTrialPlaybackState.Phase.PLAYING -> "$attempt · 正在播放"
            MediaTrialPlaybackState.Phase.PAUSED -> "$attempt · 已暂停，点击继续播放"
            MediaTrialPlaybackState.Phase.COMPLETE -> "$attempt · 播放结束"
            MediaTrialPlaybackState.Phase.FAILED -> "$attempt · ${describe(state.reason)}" +
                if (state.started) "；已开始播放，不自动切换其他视频" else "；所选候选已尝试完毕，可返回网页"
            MediaTrialPlaybackState.Phase.CLOSED -> "试播已结束"
        }
    }
    private class AndroidEngine(
        context: Context, candidate: MediaTrialPlaybackContract.Candidate, private val events: Events
    ) : Engine {
        private var closing = false
        private var prepared = false
        private val transport = MediaTrialHttp(candidate.requestContext?.resourceOrigin ?: MediaTrialHttp.origin(candidate.uri)!!,
            candidate.requestContext?.headers.orEmpty())
        private val exo = try { ExoPlayer.Builder(context).setUsePlatformDiagnostics(false)
            .setMediaSourceFactory(DefaultMediaSourceFactory(androidx.media3.datasource.DataSource.Factory {
                MediaTrialCacheDataSource(context, candidate, transport.factory())
            })
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))).build()
        } catch (error: RuntimeException) { transport.close(); throw error }
        override val player: Player get() = exo
        override val position: Long get() = exo.currentPosition
        init {
            exo.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            exo.setHandleAudioBecomingNoisy(true)
            exo.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (!closing && isPlaying) events.playing() }
                override fun onPlayerError(error: PlaybackException) { if (!closing) events.failed(errorCode(error)) }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!closing && playbackState == Player.STATE_ENDED) events.ended()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!closing && prepared && !playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
                        events.pausedByUser()
                }
            })
            val saved = dev.omniflow.omniflow.MediaOfflineDownloads.task(context,
                dev.omniflow.omniflow.MediaAutoCache.identity(candidate.uri, candidate.requestContext?.headers.orEmpty()))
            exo.setMediaItem(saved?.request?.toMediaItem() ?: mediaItem(candidate))
        }
        override fun prepare(position: Long) {
            if (position > 0) exo.seekTo(position)
            exo.playWhenReady = true
            prepared = true
            exo.prepare()
        }
        override fun close() {
            if (closing) return
            closing = true
            transport.close()
            exo.release()
        }
    }
    companion object {
        internal fun mediaItem(candidate: MediaTrialPlaybackContract.Candidate): MediaItem =
            MediaItem.Builder().setUri(candidate.uri).apply {
                MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)?.let(::setMimeType)
            }.build()
        internal fun defaultEngineFactory() = EngineFactory { app, candidate, events -> AndroidEngine(app, candidate, events) }
        const val PREPARE_TIMEOUT_MS = 12_000L
        internal fun errorCode(error: PlaybackException): String = when {
            error.errorCode in 6000..6999 -> "drm_unsupported"
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "network_timeout"
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "http_error"
            error.errorCode in 2000..2999 -> "network_error"
            error.errorCode in 3000..3999 -> "invalid_media"
            error.errorCode in 4000..4999 -> "unsupported_media"
            else -> "playback_unavailable"
        }
        internal fun describe(code: String) = when (code) {
            "drm_unsupported" -> "需要播放器授权许可，当前试播未配置"
            "prepare_timeout", "network_timeout" -> "准备或网络超时"
            "http_error" -> "服务器拒绝请求或链接已失效"
            "network_error" -> "网络、来源上下文或地址范围不满足播放要求"
            "invalid_media" -> "未能识别返回的媒体内容；可复制链接或使用其他播放器"
            "unsupported_media" -> "媒体格式或设备解码不支持"
            "empty_resource" -> "资源没有可播放内容"
            else -> "暂时无法播放此资源"
        }
    }
}
