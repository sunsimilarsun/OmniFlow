package dev.omniflow.omniflow

import android.os.Bundle
import org.json.JSONObject
import java.util.UUID

/** Retained UI state; snapshots never restart an in-flight network operation. */
internal class MediaEntryState {
    var url = ""
    var kind: String? = null
    var customUserAgent = false
    var userAgent = ""
    var pending: Pending? = null
        private set
    var completion: Result<MediaOfflineDownloads.AddResult>? = null
        private set
    var observer: (() -> Unit)? = null

    enum class Phase { PERMISSION, READY, CHOOSING, SUBMITTED, COMPLETE, REVIEW }
    data class Pending(val token: String, val item: MediaPlaylistStore.Item, val play: Boolean, var phase: Phase)

    fun chosen(): MediaPlaylistStore.Item {
        val safe = MediaSourcePolicy.safeHttpUrl(url.trim()) ?: throw IllegalArgumentException("请输入有效的 HTTP/HTTPS 媒体 URL")
        val offered = if (customUserAgent) {
            val ua = userAgent.trim()
            require(ua.isNotEmpty() && ua.length <= 384 && ua.none { it.code < 32 || it.code == 127 }) {
                "自定义 User-Agent 需为 1–384 个不含换行的字符"
            }
            mapOf("User-Agent" to ua)
        } else emptyMap()
        val safeHeaders = MediaSourcePolicy.safeHeaders(safe, offered)
        require(!customUserAgent || safeHeaders["User-Agent"] == offered["User-Agent"]) { "User-Agent 格式不可用" }
        return checkNotNull(MediaPlaylistStore.item(safe, kind ?: MediaSourcePolicy.detectKind(safe) ?: "VIDEO",
            android.net.Uri.parse(safe).host.orEmpty(), safeHeaders))
    }

    fun request(item: MediaPlaylistStore.Item, play: Boolean, permission: Boolean): Pending? {
        if (pending != null) return null
        return Pending(UUID.randomUUID().toString(), item, play, if (permission) Phase.PERMISSION else Phase.READY)
            .also { pending = it }
    }

    fun permissionReturned(): Pending? {
        val request = pending?.takeIf { it.phase == Phase.PERMISSION } ?: return null
        request.phase = Phase.READY
        return request
    }

    /** A retained request can enter the selection/submission path only once. */
    fun begin(token: String): Pending? {
        val request = pending?.takeIf { it.token == token && it.phase == Phase.READY } ?: return null
        request.phase = Phase.CHOOSING
        return request
    }

    fun submitted(token: String) {
        pending?.takeIf { it.token == token && it.phase == Phase.CHOOSING }?.phase = Phase.SUBMITTED
    }

    fun complete(token: String, result: Result<MediaOfflineDownloads.AddResult>) {
        val request = pending?.takeIf { it.token == token && it.phase in setOf(Phase.CHOOSING, Phase.SUBMITTED) } ?: return
        if ((result.exceptionOrNull() as? MediaTransferException)?.reason == "SELECTION_CANCELLED" && request.phase != Phase.SUBMITTED) {
            request.phase = Phase.READY
        } else {
            request.phase = Phase.COMPLETE
            completion = result
        }
        observer?.invoke()
    }

    fun takeCompletion(): Pair<Pending, Result<MediaOfflineDownloads.AddResult>>? {
        val request = pending?.takeIf { it.phase == Phase.COMPLETE } ?: return null
        val result = completion ?: return null
        pending = null; completion = null
        return request to result
    }

    fun discardUnsubmitted() {
        if (pending?.phase in setOf(Phase.PERMISSION, Phase.READY, Phase.REVIEW)) pending = null
    }

    fun save(out: Bundle) {
        out.putString("entry.url", url.take(8192)); out.putString("entry.kind", kind)
        out.putBoolean("entry.customUa", customUserAgent); out.putString("entry.ua", userAgent.take(384))
        pending?.let {
            out.putString("entry.pending", JSONObject().put("token", it.token).put("item", it.item.json())
                .put("play", it.play).put("phase", it.phase.name).toString())
        }
    }

    companion object {
        fun restore(saved: Bundle?): MediaEntryState = MediaEntryState().apply {
            if (saved == null) return@apply
            url = saved.getString("entry.url").orEmpty().take(8192)
            kind = saved.getString("entry.kind")?.takeIf { it in setOf("HLS", "DASH", "AUDIO", "VIDEO") }
            customUserAgent = saved.getBoolean("entry.customUa")
            userAgent = saved.getString("entry.ua").orEmpty().take(384)
            pending = runCatching {
                val root = JSONObject(saved.getString("entry.pending") ?: return@runCatching null)
                val obj = root.getJSONObject("item")
                val item = MediaPlaylistStore.item(obj.getString("url"), obj.getString("kind"), obj.getString("title"),
                    mapOf("Referer" to obj.optString("referer"), "User-Agent" to obj.optString("userAgent")))
                    ?: return@runCatching null
                require(item.id == obj.getString("id"))
                val old = Phase.valueOf(root.getString("phase"))
                val restored = when (old) {
                    Phase.PERMISSION -> Phase.PERMISSION
                    Phase.READY, Phase.CHOOSING -> Phase.READY
                    else -> Phase.REVIEW // No automatic replay after process death/unknown acceptance.
                }
                Pending(root.getString("token"), item, root.getBoolean("play"), restored)
            }.getOrNull()
        }
    }
}
