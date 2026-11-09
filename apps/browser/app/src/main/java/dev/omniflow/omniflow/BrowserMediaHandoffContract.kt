package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale
import java.util.UUID

/** Browser sender's V1 codec. No Core, Android, Media service, cookie store or database access. */
object BrowserMediaHandoffContract {
    const val ACTION = "dev.omniflow.media.action.HANDOFF"
    const val TARGET_PACKAGE = "dev.omniflow.media"
    const val EXTRA_REQUEST = "dev.omniflow.media.extra.REQUEST"
    const val VERSION = 1
    const val MAX_JSON_BYTES = 24576
    val operations = setOf("play", "download", "play_and_save", "open_library")
    private val opaqueId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val mimePattern = Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+*-]+")
    private val reasonCodes = setOf("invalid_request", "unsupported_version", "unsupported_operation",
        "unsupported_media", "permission_denied", "needs_login_context", "protected_content",
        "link_expired", "unavailable", "user_cancelled", "busy", "storage_unavailable")

    class InvalidRequest(val reasonCode: String) : IllegalArgumentException(reasonCode)

    data class RequestContext(val resourceOrigin: String, val headers: Map<String, String>) {
        override fun toString(): String = "RequestContext(headers=${headers.keys.sorted()})"
    }

    data class Request(
        val version: Int = VERSION,
        val requestId: String,
        val operation: String,
        val uri: String? = null,
        val title: String? = null,
        val mimeType: String? = null,
        val pageUrl: String? = null,
        val requestContext: RequestContext? = null
    ) {
        // A signed URL must not accidentally leak through a diagnostic interpolation.
        override fun toString(): String = "MediaRequest(version=$version, requestId=$requestId, operation=$operation)"
    }

    data class Receipt(val requestId: String, val status: String, val taskId: String?, val reason: String?) {
        override fun toString(): String = "MediaReceipt(requestId=$requestId, status=$status, reason=$reason)"
    }

    /**
     * Preserve the exact media URI including query ordering and signatures. The optional page URL is
     * deliberately reduced to its origin. Context has an explicit resource-origin scope and permits
     * only User-Agent and an HTTPS page-origin Referer. Credential export is unsupported in this V1
     * sender; a session-dependent resource stays in the webpage with a needs-context explanation.
     */
    fun prepare(
        operation: String,
        uri: String? = null,
        title: String? = null,
        mimeType: String? = null,
        pageUrl: String? = null,
        safeHeaders: Map<String, String> = emptyMap(),
        requestId: String = UUID.randomUUID().toString()
    ): Request {
        val resource = uri?.let(::httpOrigin)
        // A page fragment is navigation state, not part of the exported origin. Media URI fragments
        // remain rejected; only this origin-only page metadata path removes them.
        val page = pageUrl?.takeIf { it.length <= 8192 && it.none { ch -> ch.code <= 32 || ch.code == 127 } }
            ?.substringBefore('#')?.let(::httpOrigin)
        val headers = linkedMapOf<String, String>()
        safeHeaders.entries.singleOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { cleanText(it, 384) }?.let { headers["User-Agent"] = it }
        if (resource?.startsWith("https://") == true && page?.startsWith("https://") == true) {
            safeHeaders.entries.singleOrNull { it.key.equals("Referer", true) }?.value
                ?.takeIf { httpOrigin(it) == page }?.let { headers["Referer"] = page }
        }
        val request = Request(requestId = requestId, operation = operation, uri = uri,
            title = title?.filter { it.code >= 32 && it.code != 127 }?.take(256)
                ?.let { if (it.isNotEmpty() && Character.isHighSurrogate(it.last())) it.dropLast(1) else it }
                ?.takeIf { cleanText(it, 256) },
            mimeType = mimeType?.takeIf { it.length <= 128 && mimePattern.matches(it) },
            pageUrl = page,
            requestContext = resource?.let { if (headers.isEmpty()) null else RequestContext(it, headers.toMap()) })
        validate(request)
        return request
    }

    fun validate(request: Request) {
        if (request.version != VERSION) invalid("unsupported_version")
        if (!opaqueId.matches(request.requestId)) invalid()
        if (request.operation !in operations) invalid("unsupported_operation")
        if (request.operation != "open_library" && !validHttpUri(request.uri)) invalid()
        if (request.uri != null && !validHttpUri(request.uri)) invalid()
        if (request.operation == "open_library" &&
            listOf(request.uri, request.title, request.mimeType, request.pageUrl, request.requestContext).any { it != null }) invalid()
        if (request.title != null && !cleanText(request.title, 256)) invalid()
        if (request.mimeType != null &&
            (request.mimeType.length > 128 || !mimePattern.matches(request.mimeType))) invalid()
        if (request.pageUrl != null && request.pageUrl != httpOrigin(request.pageUrl)) invalid()
        request.requestContext?.let { context ->
            if (context.resourceOrigin != request.uri?.let(::httpOrigin)) invalid()
            if (context.headers.isEmpty() || context.headers.size > 2 ||
                context.headers.keys.any { it !in setOf("User-Agent", "Referer") }) invalid()
            context.headers["User-Agent"]?.let { if (!cleanText(it, 384)) invalid() }
            context.headers["Referer"]?.let {
                if (!context.resourceOrigin.startsWith("https://") || !it.startsWith("https://") ||
                    it != httpOrigin(it) || it != request.pageUrl) invalid()
            }
        }
    }

    fun encode(request: Request): String {
        validate(request)
        val fields = linkedMapOf<String, Any?>("version" to request.version.toLong(),
            "requestId" to request.requestId, "operation" to request.operation)
        request.uri?.let { fields["uri"] = it }
        request.title?.let { fields["title"] = it }
        request.mimeType?.let { fields["mimeType"] = it }
        request.pageUrl?.let { fields["pageUrl"] = it }
        request.requestContext?.let { fields["requestContext"] = linkedMapOf(
            "resourceOrigin" to it.resourceOrigin, "headers" to it.headers) }
        val json = writeJson(fields)
        if (json.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) invalid()
        return json
    }

    /** Strict decoder also used by the independent test receiver; never silently coerces fields. */
    fun decodeRequest(json: String): Request {
        val fields = JsonReader(json).read()
        if (fields.keys.any { it !in setOf("version", "requestId", "operation", "uri", "title",
                "mimeType", "pageUrl", "requestContext") }) invalid()
        val version = fields["version"] as? Long ?: invalid()
        if (version != VERSION.toLong()) invalid("unsupported_version")
        val context = fields["requestContext"]?.let { raw ->
            val obj = objectValue(raw)
            if (obj.keys != setOf("resourceOrigin", "headers")) invalid()
            val headers = objectValue(obj["headers"]).mapValues { (_, value) -> value as? String ?: invalid() }
            RequestContext(obj.requiredString("resourceOrigin"), headers)
        }
        val request = Request(version.toInt(), fields.requiredString("requestId"),
            fields.requiredString("operation"), fields.optionalString("uri"), fields.optionalString("title"),
            fields.optionalString("mimeType"), fields.optionalString("pageUrl"), context)
        validate(request)
        return request
    }

    /** Activity result uses the same REQUEST extra. Unknown receiver reason text is not exposed. */
    fun decodeReceipt(json: String, expectedRequestId: String): Receipt {
        if (!opaqueId.matches(expectedRequestId)) invalid()
        val fields = JsonReader(json).read()
        if (fields.keys.any { it !in setOf("requestId", "status", "taskId", "reason") }) invalid()
        val requestId = fields.requiredString("requestId")
        if (requestId != expectedRequestId) invalid("mismatched_receipt")
        val status = fields.requiredString("status")
        if (status !in setOf("accepted", "reused", "rejected")) invalid("invalid_receipt")
        val taskId = fields.optionalString("taskId")
        if (taskId != null && !opaqueId.matches(taskId)) invalid("invalid_receipt")
        val rawReason = fields.optionalString("reason")
        if (rawReason != null && !cleanText(rawReason, 256)) invalid("invalid_receipt")
        val reason = rawReason?.lowercase(Locale.ROOT)?.takeIf { it in reasonCodes }
            ?: if (status == "rejected") "unavailable" else null
        return Receipt(requestId, status, taskId, reason)
    }

    /** The receiving app must apply this scope check again on every redirect and subresource. */
    fun headersForTarget(context: RequestContext?, targetUrl: String): Map<String, String> {
        if (context == null || context.resourceOrigin != httpOrigin(targetUrl)) return emptyMap()
        if (context.headers.keys.any { it !in setOf("User-Agent", "Referer") }) return emptyMap()
        if (context.headers["User-Agent"]?.let { !cleanText(it, 384) } == true) return emptyMap()
        if (context.headers["Referer"]?.let {
                !context.resourceOrigin.startsWith("https://") || !it.startsWith("https://") || it != httpOrigin(it)
            } == true) return emptyMap()
        return context.headers.toMap()
    }

    /** Conservative clipboard policy: a query may be a credential, even if its key is unrecognised. */
    fun mayCopyPublicLink(uri: String, verified: Boolean, requiresContext: Boolean, userConfirmedPublic: Boolean): Boolean {
        if (!verified || requiresContext || !userConfirmedPublic || !validHttpUri(uri)) return false
        return try { URI(uri).rawQuery == null } catch (_: Exception) { false }
    }

    fun validHttpUri(raw: String?): Boolean {
        if (raw == null || raw.length !in 1..8192 || raw.any { it.code <= 32 || it.code == 127 }) return false
        return try {
            val uri = URI(raw)
            uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null &&
                uri.port != 0 && uri.port in -1..65535
        } catch (_: Exception) { false }
    }

    fun httpOrigin(raw: String): String? {
        if (!validHttpUri(raw)) return null
        return try {
            val uri = URI(raw)
            val scheme = uri.scheme.lowercase(Locale.ROOT)
            val host = uri.host.lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
            val address = if (':' in host) "[$host]" else host
            val defaultPort = if (scheme == "https") 443 else 80
            "$scheme://$address" + (if (uri.port < 0 || uri.port == defaultPort) "" else ":${uri.port}") + "/"
        } catch (_: Exception) { null }
    }

    private fun cleanText(value: String, maximum: Int): Boolean = value.length in 1..maximum &&
        value.none { it.code < 32 || it.code == 127 } && validSurrogates(value)

    private fun validSurrogates(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val ch = value[index++]
            if (Character.isHighSurrogate(ch)) {
                if (index == value.length || !Character.isLowSurrogate(value[index++])) return false
            } else if (Character.isLowSurrogate(ch)) return false
        }
        return true
    }

    private fun invalid(reason: String = "invalid_request"): Nothing = throw InvalidRequest(reason)
    private fun Map<String, Any?>.requiredString(key: String): String = this[key] as? String ?: invalid()
    private fun Map<String, Any?>.optionalString(key: String): String? = when (val value = this[key]) {
        null -> null
        is String -> value
        else -> invalid()
    }
    private fun objectValue(raw: Any?): Map<String, Any?> {
        if (raw !is Map<*, *> || raw.keys.any { it !is String }) invalid()
        @Suppress("UNCHECKED_CAST")
        return raw as Map<String, Any?>
    }

    private fun writeJson(value: Any?): String = when (value) {
        null -> "null"
        is Long -> value.toString()
        is String -> buildString {
            append('"')
            for (ch in value) when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                else -> if (ch.code < 32) append("\\u").append(ch.code.toString(16).padStart(4, '0')) else append(ch)
            }
            append('"')
        }
        is Map<*, *> -> value.entries.joinToString(prefix = "{", postfix = "}", separator = ",") {
            writeJson(it.key as String) + ":" + writeJson(it.value)
        }
        else -> invalid()
    }

    /** Deliberately small JSON subset: objects, strings, integers and null; no coercion or duplicate keys. */
    private class JsonReader(private val source: String) {
        private var offset = 0
        fun read(): Map<String, Any?> {
            if (source.length > MAX_JSON_BYTES || source.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) invalid()
            val result = objectValue(value(0))
            spaces()
            if (offset != source.length) invalid()
            return result
        }
        private fun value(depth: Int): Any? {
            if (depth > 4) invalid()
            spaces()
            if (offset == source.length) invalid()
            return when (source[offset]) {
                '{' -> {
                    offset++
                    val fields = linkedMapOf<String, Any?>()
                    spaces()
                    if (consume('}')) fields else {
                        while (true) {
                            spaces()
                            if (offset == source.length || source[offset] != '"') invalid()
                            val key = string()
                            if (key.length > 128 || fields.size >= 16 || fields.containsKey(key)) invalid()
                            spaces()
                            if (!consume(':')) invalid()
                            fields[key] = value(depth + 1)
                            spaces()
                            if (consume('}')) break
                            if (!consume(',')) invalid()
                        }
                        fields
                    }
                }
                '"' -> string()
                'n' -> { if (!source.startsWith("null", offset)) invalid(); offset += 4; null }
                '-', in '0'..'9' -> {
                    val start = offset
                    consume('-')
                    if (offset == source.length || source[offset] !in '0'..'9') invalid()
                    if (source[offset] == '0') offset++
                    else while (offset < source.length && source[offset] in '0'..'9') offset++
                    source.substring(start, offset).toLongOrNull() ?: invalid()
                }
                else -> invalid()
            }
        }
        private fun string(): String {
            if (!consume('"')) invalid()
            val result = StringBuilder()
            while (offset < source.length) {
                val ch = source[offset++]
                if (ch == '"') {
                    val text = result.toString()
                    if (!validSurrogates(text)) invalid()
                    return text
                }
                if (ch.code < 32 || result.length >= 8192) invalid()
                if (ch != '\\') result.append(ch) else {
                    if (offset == source.length) invalid()
                    result.append(when (val escaped = source[offset++]) {
                        '"', '\\', '/' -> escaped
                        'b' -> '\b'
                        'f' -> '\u000c'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'u' -> {
                            if (offset + 4 > source.length) invalid()
                            val hex = source.substring(offset, offset + 4)
                            if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) invalid()
                            val code = hex.toIntOrNull(16) ?: invalid()
                            offset += 4
                            code.toChar()
                        }
                        else -> invalid()
                    })
                }
            }
            invalid()
        }
        private fun consume(ch: Char): Boolean = if (offset < source.length && source[offset] == ch) {
            offset++; true
        } else false
        private fun spaces() { while (offset < source.length && source[offset] in " \n\r\t") offset++ }
    }
}
