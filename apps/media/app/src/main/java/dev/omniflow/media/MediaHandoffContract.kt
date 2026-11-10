package dev.omniflow.media

import org.json.JSONObject
import org.json.JSONTokener
import dev.omniflow.omniflow.MediaPortableJsonGuard
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** Independent-APK contract. No Core ABI, Android component or caller identity in the wire data. */
object MediaHandoffContract {
    const val ACTION = "dev.omniflow.media.action.HANDOFF"
    const val TARGET_PACKAGE = "dev.omniflow.media"
    const val EXTRA_REQUEST = "dev.omniflow.media.extra.REQUEST"
    const val EXTRA_RECEIPT = "dev.omniflow.media.extra.RECEIPT"
    const val VERSION = 1
    const val MAX_BYTES = 24 * 1024
    const val MAX_URI = 8192
    const val MAX_TITLE = 256
    private val requestIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val controls = Regex("[\\x00-\\x1f\\x7f]")
    private val keys = setOf("version", "requestId", "operation", "uri", "title", "mimeType", "pageUrl", "requestContext")

    enum class Operation(val wire: String) {
        PLAY("play"), DOWNLOAD("download"), PLAY_AND_SAVE("play_and_save"), OPEN_LIBRARY("open_library");
        val persistent: Boolean get() = this == DOWNLOAD || this == PLAY_AND_SAVE
    }

    object Reason {
        const val INVALID_REQUEST = "INVALID_REQUEST"
        const val UNSUPPORTED_VERSION = "UNSUPPORTED_VERSION"
        const val REQUEST_TOO_LARGE = "REQUEST_TOO_LARGE"
        const val UNSUPPORTED_URI = "UNSUPPORTED_URI"
        const val UNSUPPORTED_OPERATION = "UNSUPPORTED_OPERATION"
        const val CONTEXT_UNSUPPORTED = "CONTEXT_UNSUPPORTED"
        const val URI_PERMISSION_REQUIRED = "URI_PERMISSION_REQUIRED"
        const val IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT"
        const val REQUEST_IN_PROGRESS = "REQUEST_IN_PROGRESS"
        const val USER_CANCELLED = "USER_CANCELLED"
        const val STORAGE_ERROR = "STORAGE_ERROR"
        const val PREPARE_FAILED = "PREPARE_FAILED"
        const val NOT_VOD = "NOT_VOD"
        const val AUTH_REFRESH_REQUIRED = "AUTH_REFRESH_REQUIRED"
        const val LOW_SPACE = "LOW_SPACE"
        const val TASK_PAUSED = "TASK_PAUSED"
        const val TASK_FAILED = "TASK_FAILED"
        const val BUSY = "BUSY"
        const val THROTTLED = "THROTTLED"
        const val RESULT_UNKNOWN = "RESULT_UNKNOWN"
        const val PLAYBACK_UNAVAILABLE = "PLAYBACK_UNAVAILABLE"
        const val REFRESH_REQUIRED = "REFRESH_REQUIRED"
    }

    data class Request(
        val requestId: String,
        val operation: Operation,
        val uri: String? = null,
        val title: String? = null,
        val mimeType: String? = null,
        val pageUrl: String? = null,
        val headers: Map<String, String> = emptyMap()
    ) {
        val isContent: Boolean get() = uri?.startsWith("content://", true) == true
        override fun toString(): String = "MediaRequest(requestId=$requestId, operation=${operation.wire})"

        /** Request replay is separate from the engine's resource identity. No URL query stripping. */
        fun fingerprint(): String = digest(listOf(
            operation.wire, uri.orEmpty(), title.orEmpty(), mimeType.orEmpty(), pageUrl.orEmpty(),
            headers.toSortedMap().entries.joinToString("\u0000") { it.key + "\u0000" + it.value }
        ).joinToString("\u0001"))

        fun kind(): String {
            val mime = mimeType.orEmpty().lowercase(Locale.ROOT)
            val path = runCatching { URI(uri.orEmpty()).path }.getOrNull().orEmpty().lowercase(Locale.ROOT)
            return when {
                mime in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl") || path.endsWith(".m3u8") -> "HLS"
                mime == "application/dash+xml" || path.endsWith(".mpd") -> "DASH"
                mime.startsWith("audio/") || path.substringAfterLast('.') in setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac") -> "AUDIO"
                else -> "VIDEO"
            }
        }

        /** Host only: signed queries, credentials and document paths never appear in confirmation. */
        fun sourceLabel(): String = if (isContent) "已授权的本地媒体" else
            runCatching { URI(uri.orEmpty()).host }.getOrNull()?.take(160) ?: "媒体库"

        fun toJson(): String = JSONObject().put("version", VERSION).put("requestId", requestId)
            .put("operation", operation.wire).apply {
                uri?.let { put("uri", it) }; title?.let { put("title", it) }
                mimeType?.let { put("mimeType", it) }; pageUrl?.let { put("pageUrl", it) }
                if (headers.isNotEmpty()) put("requestContext", JSONObject()
                    .put("resourceOrigin", httpOrigin(uri.orEmpty())).put("headers", JSONObject(headers)))
            }.toString()
    }

    data class Receipt(val requestId: String, val status: String, val taskId: String? = null, val reason: String? = null) {
        init { require(status in setOf("accepted", "reused", "rejected")) }
        fun toJson(): String = JSONObject().put("requestId", requestId)
            .put("status", status).put("taskId", taskId ?: JSONObject.NULL)
            .put("reason", reason ?: JSONObject.NULL).toString()
    }

    data class Parsed(val request: Request?, val reason: String?, val requestId: String = "")

    fun parse(raw: String?): Parsed {
        if (raw == null) return Parsed(null, Reason.INVALID_REQUEST)
        if (raw.length > MAX_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES)
            return Parsed(null, Reason.REQUEST_TOO_LARGE)
        val obj = try {
            MediaPortableJsonGuard.rejectDuplicateKeys(raw)
            val tokener = JSONTokener(raw)
            val result = tokener.nextValue() as? JSONObject ?: return Parsed(null, Reason.INVALID_REQUEST)
            if (tokener.nextClean() != '\u0000') return Parsed(null, Reason.INVALID_REQUEST)
            result
        } catch (_: Exception) { return Parsed(null, Reason.INVALID_REQUEST) }
        val id = (obj.opt("requestId") as? String)?.takeIf { requestIdPattern.matches(it) }.orEmpty()
        fun invalid(reason: String) = Parsed(null, reason, id)
        if (id.isEmpty() || obj.keys().asSequence().any { it !in keys }) return invalid(Reason.INVALID_REQUEST)
        val version = obj.opt("version")
        if (version !is Int && version !is Long) return invalid(Reason.INVALID_REQUEST)
        if ((version as Number).toLong() != VERSION.toLong()) return invalid(Reason.UNSUPPORTED_VERSION)
        val op = Operation.entries.firstOrNull { it.wire == obj.opt("operation") }
            ?: return invalid(Reason.UNSUPPORTED_OPERATION)
        fun text(name: String, limit: Int): String? {
            if (!obj.has(name)) return null
            val value = obj.opt(name) as? String ?: throw Invalid(Reason.INVALID_REQUEST)
            if (value.isBlank() || value.length > limit || controls.containsMatchIn(value) || !validSurrogates(value)) throw Invalid(Reason.INVALID_REQUEST)
            return value
        }
        try {
            val uri = text("uri", MAX_URI)
            val title = text("title", MAX_TITLE)
            val mime = text("mimeType", 128)?.lowercase(Locale.ROOT)
            val pageUrl = text("pageUrl", MAX_URI)
            if (mime != null && !Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+*-]+").matches(mime)) return invalid(Reason.INVALID_REQUEST)
            if (pageUrl != null && validHttp(pageUrl) == null) return invalid(Reason.UNSUPPORTED_URI)
            if (op == Operation.OPEN_LIBRARY) {
                if (uri != null || obj.has("requestContext")) return invalid(Reason.INVALID_REQUEST)
            } else {
                if (uri == null || validUri(uri) == null) return invalid(Reason.UNSUPPORTED_URI)
                // Copying an arbitrary provider stream into the download cache is not implemented.
                if (uri.startsWith("content://", true) && op.persistent) return invalid(Reason.UNSUPPORTED_OPERATION)
            }
            val headers = parseContext(obj, uri, pageUrl)
            return Parsed(Request(id, op, uri, title, mime, pageUrl, headers), null, id)
        } catch (failure: Invalid) { return invalid(failure.reason) }
    }

    private fun parseContext(obj: JSONObject, uri: String?, pageUrl: String?): Map<String, String> {
        if (!obj.has("requestContext")) return emptyMap()
        val context = obj.opt("requestContext") as? JSONObject ?: throw Invalid(Reason.INVALID_REQUEST)
        if (context.keys().asSequence().any { it !in setOf("resourceOrigin", "headers") }) throw Invalid(Reason.CONTEXT_UNSUPPORTED)
        if (context.has("resourceOrigin")) {
            val origin = context.opt("resourceOrigin") as? String ?: throw Invalid(Reason.INVALID_REQUEST)
            if (uri == null || origin != httpOrigin(uri)) throw Invalid(Reason.CONTEXT_UNSUPPORTED)
        }
        if (!context.has("headers")) return emptyMap()
        val supplied = context.opt("headers") as? JSONObject ?: throw Invalid(Reason.INVALID_REQUEST)
        if (supplied.length() > 2) throw Invalid(Reason.CONTEXT_UNSUPPORTED)
        if (uri == null || validHttp(uri) == null) throw Invalid(Reason.CONTEXT_UNSUPPORTED)
        val result = linkedMapOf<String, String>()
        for (key in supplied.keys()) {
            val value = supplied.opt(key) as? String ?: throw Invalid(Reason.INVALID_REQUEST)
            if (controls.containsMatchIn(value) || value.isBlank() || !validSurrogates(value)) throw Invalid(Reason.INVALID_REQUEST)
            when (key.lowercase(Locale.ROOT)) {
                "user-agent" -> {
                    if (value.length > 384 || result.containsKey("User-Agent")) throw Invalid(Reason.INVALID_REQUEST)
                    result["User-Agent"] = value
                }
                "referer" -> {
                    val origin = httpsOrigin(value) ?: throw Invalid(Reason.CONTEXT_UNSUPPORTED)
                    if (!uri.startsWith("https://", true) || pageUrl == null || httpsOrigin(pageUrl) != origin ||
                        result.containsKey("Referer")) throw Invalid(Reason.CONTEXT_UNSUPPORTED)
                    // Explicitly permit only an origin; do not silently discard signed paths/query.
                    val ref = URI(value)
                    if (ref.rawQuery != null || ref.rawFragment != null || ref.rawPath.orEmpty() !in setOf("", "/"))
                        throw Invalid(Reason.CONTEXT_UNSUPPORTED)
                    result["Referer"] = origin
                }
                else -> throw Invalid(Reason.CONTEXT_UNSUPPORTED)
            }
        }
        return result
    }

    fun validUri(raw: String): String? {
        if (raw.length !in 1..MAX_URI || controls.containsMatchIn(raw) || raw != raw.trim()) return null
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        if (parsed.scheme.equals("content", true)) {
            if (parsed.rawUserInfo != null || parsed.port != -1 || parsed.rawFragment != null ||
                parsed.rawAuthority?.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) != true ||
                parsed.rawPath.isNullOrEmpty()) return null
            return raw
        }
        return validHttp(raw)
    }

    fun validHttp(raw: String): String? {
        if (raw.length !in 1..MAX_URI || controls.containsMatchIn(raw) || raw != raw.trim()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.isAbsolute || uri.scheme.lowercase(Locale.ROOT) !in setOf("http", "https") ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawFragment != null ||
            uri.port !in -1..65535 || uri.port == 0) return null
        // Signed URLs are kept byte-for-byte, including the complete query.
        return raw
    }

    private fun httpsOrigin(raw: String): String? = httpOrigin(raw)?.takeIf { it.startsWith("https://") }

    private fun httpOrigin(raw: String): String? {
        if (validHttp(raw) == null) return null
        val uri = URI(raw)
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val host = uri.host.lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        val address = if (':' in host) "[$host]" else host
        val defaultPort = if (scheme == "https") 443 else 80
        return "$scheme://$address" + (if (uri.port < 0 || uri.port == defaultPort) "" else ":${uri.port}") + "/"
    }

    private fun validSurrogates(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index++]
            if (Character.isHighSurrogate(char)) {
                if (index == value.length || !Character.isLowSurrogate(value[index++])) return false
            } else if (Character.isLowSurrogate(char)) return false
        }
        return true
    }

    internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private class Invalid(val reason: String) : Exception()
}
