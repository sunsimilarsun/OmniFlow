package dev.omniflow.omniflow

import android.app.Activity
import androidx.annotation.Keep
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Media owns the playback controller and its callbacks. Core knows only the
 * optional WorkspaceFeatureBridge interface, not Media3/PlaybackSessionClient.
 * Constructed only after an explicit media MethodChannel call.
 */
@Keep
internal class MediaWorkspaceBridge(
    private val activity: Activity,
    @Suppress("UNUSED_PARAMETER") messenger: BinaryMessenger,
    @Suppress("UNUSED_PARAMETER") autoRegister: Boolean = false
) : WorkspaceFeatureBridge {
    @Volatile private var closed = false
    private var mediaWorkspaceClient: PlaybackSessionClient? = null
    private var mediaWorkspaceSessionId: String? = null
    private var mediaWorkspaceConnecting = false
    private var mediaWorkspaceGeneration = 0L
    private val mediaWorkspaceWaiters =
        mutableListOf<(Result<PlaybackSessionClient>) -> Unit>()


    override fun dispatch(call: MethodCall, result: MethodChannel.Result) {
        if (closed) {
            result.error("FEATURE_HOST_DETACHED", "媒体工作区已关闭", null)
            return
        }
        when (call.method) {
                    "getMediaSessionSnapshot" -> {
                        val snapshot = MediaPlaybackRuntime.currentWire()
                        if (snapshot == null) {
                            releaseMediaWorkspaceClient()
                            result.success(null)
                        } else {
                            // Snapshot reads never bind or create a Controller. Connect
                            // lazily only for an explicit playback/seek/queue action.
                            result.success(snapshot)
                        }
                    }
                    "mediaSessionCommand" -> {
                        val snapshot = MediaPlaybackRuntime.currentWire()
                        if (snapshot == null) {
                            releaseMediaWorkspaceClient()
                            result.error("NO_MEDIA_SESSION", "当前没有可控制的播放会话", null)
                            return
                        }
                        val action = call.argument<String>("action").orEmpty()
                        withMediaWorkspaceClient(result) { client ->
                            when (action) {
                                "play_pause" -> { client.toggle(); null }
                                "pause" -> { client.pause(); null }
                                "seek_by" -> {
                                    val delta = call.argument<Number>("deltaMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 偏移")
                                    client.seek(delta.coerceIn(-10 * 60_000L, 10 * 60_000L))
                                    null
                                }
                                "seek_to" -> {
                                    val position = call.argument<Number>("positionMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 位置")
                                    client.seekTo(position.coerceAtLeast(0L))
                                    null
                                }
                                "seek_to_checked" -> {
                                    val expectedSession = call.argument<String>("sessionId").orEmpty()
                                    val expectedRef = call.argument<String>("mediaRef").orEmpty()
                                    val expectedGeneration = call.argument<Number>("generation")?.toLong()
                                        ?: throw IllegalArgumentException("缺少媒体代际")
                                    val position = call.argument<Number>("positionMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 位置")
                                    if (expectedSession.isEmpty() || expectedSession.length > 96 ||
                                        expectedRef.isEmpty() || expectedRef.length > 128 ||
                                        expectedGeneration <= 0L || position < 0L) {
                                        throw IllegalArgumentException("时间点操作身份无效")
                                    }
                                    client.seekToMatched(expectedSession, expectedRef, expectedGeneration, position)
                                }
                                "previous" -> client.stepQueue(-1)
                                "next" -> client.stepQueue(1)
                                else -> throw IllegalArgumentException("不支持的媒体操作")
                            }
                        }
                    }
                    "openMediaSession" -> {
                        if (MediaPlaybackRuntime.currentWire() == null) {
                            result.error("NO_MEDIA_SESSION", "原播放会话已经结束", null)
                        } else {
                            try {
                                if (!FeatureEntryPoints.isAvailable(activity, FeatureEntryPoints.MEDIA)) {
                                    result.error("MODULE_NOT_INSTALLED", "媒体模块尚未安装", null)
                                    return
                                }
                                activity.startActivity(FeatureEntryPoints.mediaResume(activity))
                                result.success(null)
                            } catch (_: Exception) {
                                result.error("MEDIA_RESUME_FAILED", "无法恢复播放界面", null)
                            }
                        }
                    }
            else -> result.notImplemented()
        }
    }

    private fun ensureMediaWorkspaceClient(
        callback: ((Result<PlaybackSessionClient>) -> Unit)? = null,
    ) {
        val activeSessionId = MediaPlaybackRuntime.currentState()?.sessionId
        mediaWorkspaceClient?.let { existing ->
            if (activeSessionId != null && mediaWorkspaceSessionId == activeSessionId) {
                callback?.invoke(Result.success(existing))
                return
            }
            // A service restarted; an old Controller is not a handle to the new session.
            releaseMediaWorkspaceClient()
        }
        if (callback != null) mediaWorkspaceWaiters.add(callback)
        if (mediaWorkspaceConnecting) return
        if (activeSessionId == null || MediaPlaybackRuntime.currentWire() == null) {
            releaseMediaWorkspaceClient()
            return
        }
        mediaWorkspaceConnecting = true
        val ticket = ++mediaWorkspaceGeneration
        PlaybackSessionClient.connect(activity.applicationContext) { outcome ->
            if (ticket != mediaWorkspaceGeneration) {
                outcome.getOrNull()?.close()
                return@connect
            }
            mediaWorkspaceConnecting = false
            val delivered = outcome.fold(
                onSuccess = { client ->
                    if (MediaPlaybackRuntime.currentState()?.sessionId != activeSessionId ||
                        activity.isFinishing || activity.isDestroyed) {
                        client.close()
                        Result.failure<PlaybackSessionClient>(
                            IllegalStateException("Media session changed during connect"),
                        )
                    } else {
                        mediaWorkspaceClient?.close()
                        mediaWorkspaceClient = client
                        mediaWorkspaceSessionId = activeSessionId
                        Result.success(client)
                    }
                },
                onFailure = { Result.failure<PlaybackSessionClient>(it) },
            )
            val waiters = mediaWorkspaceWaiters.toList()
            mediaWorkspaceWaiters.clear()
            waiters.forEach { it(delivered) }
        }
    }

    private fun withMediaWorkspaceClient(
        result: MethodChannel.Result,
        operation: (PlaybackSessionClient) -> ListenableFuture<SessionResult>?,
    ) {
        ensureMediaWorkspaceClient { outcome ->
            outcome.onSuccess { client ->
                try {
                    val receipt = operation(client)
                    if (receipt == null) {
                        result.success(MediaPlaybackRuntime.currentWire())
                    } else {
                        receipt.addListener(
                            {
                                val command = runCatching { receipt.get() }
                                command.onSuccess { sessionResult ->
                                    if (sessionResult.resultCode == SessionResult.RESULT_SUCCESS) {
                                        result.success(MediaPlaybackRuntime.currentWire())
                                    } else {
                                        result.error(
                                            "MEDIA_COMMAND_REJECTED",
                                            "媒体会话拒绝了该操作",
                                            sessionResult.resultCode,
                                        )
                                    }
                                }.onFailure {
                                    result.error("MEDIA_COMMAND_FAILED", "媒体操作未完成", null)
                                }
                            },
                            java.util.concurrent.Executor { runnable -> activity.runOnUiThread(runnable) },
                        )
                    }
                } catch (_: IllegalArgumentException) {
                    result.error("INVALID_MEDIA_COMMAND", "媒体操作参数无效", null)
                } catch (_: Exception) {
                    result.error("MEDIA_COMMAND_FAILED", "媒体操作未完成", null)
                }
            }.onFailure {
                result.error("MEDIA_SESSION_UNAVAILABLE", "无法连接当前媒体会话", null)
            }
        }
    }

    private fun releaseMediaWorkspaceClient() {
        mediaWorkspaceGeneration += 1
        val pending = mediaWorkspaceWaiters.toList()
        mediaWorkspaceWaiters.clear()
        mediaWorkspaceClient?.close()
        mediaWorkspaceClient = null
        mediaWorkspaceSessionId = null
        mediaWorkspaceConnecting = false
        // Complete outstanding MethodChannel requests instead of leaving Dart
        // futures pending forever after a session closes or Flutter is disposed.
        val closed = Result.failure<PlaybackSessionClient>(
            IllegalStateException("Media session is no longer available"),
        )
        pending.forEach { it(closed) }
    }

    override fun close() {
        if (closed) return
        closed = true
        releaseMediaWorkspaceClient()
    }
}
