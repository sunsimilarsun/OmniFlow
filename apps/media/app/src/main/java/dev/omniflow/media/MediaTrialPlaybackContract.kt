package dev.omniflow.media

import java.util.UUID
import java.util.Locale
import java.net.URI

/** Ephemeral, user-selected playback only. V1 download validation and its credential policy stay separate. */
object MediaTrialPlaybackContract {
    const val VERSION = 2
    const val PAGE_VERSION = 3
    const val MAX_PAGE_RESOURCES = 40
    const val MAX_PAGE_JSON_BYTES = 196608
    const val MAX_CANDIDATES = 5
    const val MAX_JSON_BYTES = 24576
    private val opaqueId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val mimePattern = Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+*-]+")
    private val headerNames = setOf("User-Agent", "Referer", "Origin", "Cookie")

    class InvalidRequest(val reasonCode: String) : IllegalArgumentException(reasonCode)

    data class RequestContext(val resourceOrigin: String, val headers: Map<String, String>) {
        override fun toString(): String = "TrialContext(headers=" + headers.keys.sorted() + ")"
    }
    data class Candidate(val uri: String, val title: String? = null, val mimeType: String? = null,
        val requestContext: RequestContext? = null) {
        override fun toString(): String = "TrialCandidate(context=" + requestContext + ")"
    }
    /** Explicit page snapshot; candidates within a resource are its failover sources only. */
    data class PageResource(val id: String, val pageUrl: String, val candidates: List<Candidate>) {
        override fun toString(): String = "PageResource(id=$id, candidates=${candidates.size})"
    }
    data class Request(val requestId: String, val pageUrl: String, val candidates: List<Candidate>,
        val version: Int = VERSION, val operation: String = "play",
        val pageResources: List<PageResource> = emptyList(), val selectedResourceId: String? = null) {
        override fun toString(): String = "TrialRequest(version=" + version + ", requestId=" + requestId +
            ", candidates=" + candidates.size + ", pageResources=" + pageResources.size + ")"
    }

    fun withoutPageResources(request: Request): Request = request.copy(version = VERSION,
        pageResources = emptyList(), selectedResourceId = null).also(::validate)

    fun withPageResources(selected: Request, resources: List<PageResource>, selectedResourceId: String): Request {
        val base = withoutPageResources(selected).let { prepare(it.pageUrl, it.candidates, it.requestId, it.operation) }
        val copied = resources.map { resource -> resource.copy(candidates = resource.candidates.map { candidate ->
            candidate.copy(requestContext = candidate.requestContext?.let { it.copy(headers = it.headers.toMap()) })
        }) }
        return base.copy(version = PAGE_VERSION, pageResources = copied, selectedResourceId = selectedResourceId)
            .also { validate(it); encode(it) }
    }

    fun prepare(pageUrl: String, candidates: List<Candidate>, requestId: String = UUID.randomUUID().toString(),
                operation: String = "play"): Request {
        val page = pageUrl.substringBefore('#').let(::httpOrigin) ?: invalid()
        // Copy caller-owned collections: no mutation after validation may change the transmitted context.
        val copied = candidates.map { it.copy(requestContext = it.requestContext?.let { context ->
            context.copy(headers = context.headers.toMap())
        }) }
        return Request(requestId, page, copied, operation = operation).also(::validate)
    }

    fun validate(request: Request) {
        if (request.version !in setOf(VERSION, PAGE_VERSION)) invalid("unsupported_version")
        if (request.version == VERSION && (request.pageResources.isNotEmpty() || request.selectedResourceId != null)) invalid()
        if (request.version == PAGE_VERSION) {
            if (request.pageResources.size !in 1..MAX_PAGE_RESOURCES ||
                request.pageResources.map { it.id }.distinct().size != request.pageResources.size ||
                request.pageResources.any { !opaqueId.matches(it.id) }) invalid()
            val selected = request.pageResources.singleOrNull { it.id == request.selectedResourceId } ?: invalid()
            if (selected.pageUrl != request.pageUrl || selected.candidates != request.candidates) invalid()
            request.pageResources.forEach { validate(Request(request.requestId, it.pageUrl, it.candidates)) }
        }
        if (request.operation !in setOf("play", "save")) invalid("unsupported_operation")
        if (request.operation == "save" && request.candidates.size != 1) invalid()
        if (!opaqueId.matches(request.requestId) || request.pageUrl != httpOrigin(request.pageUrl)) invalid()
        if (request.candidates.size !in 1..MAX_CANDIDATES ||
            request.candidates.map { it.uri }.distinct().size != request.candidates.size) invalid()
        for (candidate in request.candidates) {
            if (!validHttpUri(candidate.uri)) invalid("unsupported_uri")
            candidate.title?.let { if (!cleanText(it, 256)) invalid() }
            candidate.mimeType?.let { if (it.length > 128 || !mimePattern.matches(it)) invalid() }
            candidate.requestContext?.let { context ->
                if (context.resourceOrigin != httpOrigin(candidate.uri) || context.headers.isEmpty() ||
                    context.headers.size > 4 || context.headers.keys.any { it !in headerNames }) invalid()
                context.headers["User-Agent"]?.let { if (!cleanText(it, 384)) invalid() }
                context.headers["Referer"]?.let {
                    if (!cleanText(it, 2048) || !validHttpUri(it) || httpOrigin(it) != request.pageUrl ||
                        !it.startsWith("https://") || !context.resourceOrigin.startsWith("https://")) invalid()
                }
                context.headers["Origin"]?.let {
                    if (it != request.pageUrl.removeSuffix("/") || !it.startsWith("https://") ||
                        !context.resourceOrigin.startsWith("https://")) invalid()
                }
                context.headers["Cookie"]?.let {
                    if (!cleanText(it, 4096) || !context.resourceOrigin.startsWith("https://")) invalid()
                }
            }
        }
    }

    private fun candidateFields(candidates: List<Candidate>): List<Map<String, Any?>> = candidates.map { candidate ->
        linkedMapOf<String, Any?>("uri" to candidate.uri).apply {
            candidate.title?.let { put("title", it) }
            candidate.mimeType?.let { put("mimeType", it) }
            candidate.requestContext?.let { context -> put("requestContext", linkedMapOf(
                "resourceOrigin" to context.resourceOrigin, "headers" to context.headers)) }
        }
    }

    fun encode(request: Request): String {
        validate(request)
        val fields = linkedMapOf<String, Any?>("version" to request.version.toLong(),
            "requestId" to request.requestId, "operation" to request.operation, "pageUrl" to request.pageUrl,
            "candidates" to candidateFields(request.candidates))
        if (request.version == PAGE_VERSION) {
            fields["selectedResourceId"] = request.selectedResourceId
            fields["pageResources"] = request.pageResources.map { resource -> linkedMapOf(
                "id" to resource.id, "pageUrl" to resource.pageUrl, "candidates" to candidateFields(resource.candidates)) }
        }
        return writeJson(fields).also {
            if (it.toByteArray(Charsets.UTF_8).size > byteLimit(request.version)) invalid("request_too_large")
        }
    }

    private fun decodeCandidates(raw: Any?): List<Candidate> = (raw as? List<*> ?: invalid()).map { value ->
        val entry = objectValue(value)
        if (entry.keys.any { it !in setOf("uri", "title", "mimeType", "requestContext") }) invalid()
        val context = entry["requestContext"]?.let { rawContext ->
            val obj = objectValue(rawContext)
            if (obj.keys != setOf("resourceOrigin", "headers")) invalid()
            val headers = objectValue(obj["headers"]).mapValues { (_, header) -> header as? String ?: invalid() }
            RequestContext(obj.requiredString("resourceOrigin"), headers)
        }
        Candidate(entry.requiredString("uri"), entry.optionalString("title"), entry.optionalString("mimeType"), context)
    }

    fun decodeRequest(json: String): Request {
        val fields = JsonReader(json).read()
        val version = fields["version"] as? Long ?: invalid()
        if (version != VERSION.toLong() && version != PAGE_VERSION.toLong()) invalid("unsupported_version")
        val allowed = setOf("version", "requestId", "operation", "pageUrl", "candidates") +
            if (version == PAGE_VERSION.toLong()) setOf("pageResources", "selectedResourceId") else emptySet()
        if (fields.keys.any { it !in allowed }) invalid()
        if (json.toByteArray(Charsets.UTF_8).size > byteLimit(version.toInt())) invalid("request_too_large")
        val resources = if (version == PAGE_VERSION.toLong()) (fields["pageResources"] as? List<*> ?: invalid()).map {
            val entry = objectValue(it)
            if (entry.keys != setOf("id", "pageUrl", "candidates")) invalid()
            PageResource(entry.requiredString("id"), entry.requiredString("pageUrl"), decodeCandidates(entry["candidates"]))
        } else emptyList()
        return Request(fields.requiredString("requestId"), fields.requiredString("pageUrl"), decodeCandidates(fields["candidates"]),
            version.toInt(), fields.requiredString("operation"), resources,
            if (version == PAGE_VERSION.toLong()) fields.requiredString("selectedResourceId") else null).also(::validate)
    }

    private fun byteLimit(version: Int) = if (version == PAGE_VERSION) MAX_PAGE_JSON_BYTES else MAX_JSON_BYTES

    /** The network receiver must also enforce scope on every redirect and subresource, before opening it. */
    fun headersForTarget(context: RequestContext?, targetUrl: String): Map<String, String> {
        if (context == null || context.resourceOrigin != httpOrigin(targetUrl) ||
            context.headers.isEmpty() || context.headers.keys.any { it !in headerNames }) return emptyMap()
        if (context.headers["User-Agent"]?.let { !cleanText(it, 384) } == true) return emptyMap()
        if (context.headers["Cookie"]?.let {
                !context.resourceOrigin.startsWith("https://") || !cleanText(it, 4096)
            } == true) return emptyMap()
        if (context.headers["Referer"]?.let {
                !context.resourceOrigin.startsWith("https://") || !it.startsWith("https://") ||
                    !cleanText(it, 2048) || !validHttpUri(it)
            } == true) return emptyMap()
        if (context.headers["Origin"]?.let {
                !context.resourceOrigin.startsWith("https://") || !it.startsWith("https://") ||
                    it != httpOrigin(it)?.removeSuffix("/")
            } == true) return emptyMap()
        return context.headers.toMap()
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

    private fun cleanText(value: String, maximum: Int): Boolean = value.length in 1..maximum && value.isNotBlank() &&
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
        is List<*> -> value.joinToString(prefix = "[", postfix = "]", separator = ",") { writeJson(it) }
        else -> invalid()
    }

    /** Deliberately small JSON subset: objects, bounded arrays, strings, integers and null. */
    private class JsonReader(private val source: String) {
        private var offset = 0
        fun read(): Map<String, Any?> {
            if (source.length > MAX_PAGE_JSON_BYTES || source.toByteArray(Charsets.UTF_8).size > MAX_PAGE_JSON_BYTES) invalid()
            val result = objectValue(value(0))
            spaces()
            if (offset != source.length) invalid()
            return result
        }
        private fun value(depth: Int): Any? {
            if (depth > 8) invalid()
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
                '[' -> {
                    offset++
                    val entries = mutableListOf<Any?>()
                    spaces()
                    if (consume(']')) entries else {
                        while (true) {
                            if (entries.size >= MAX_PAGE_RESOURCES) invalid()
                            entries += value(depth + 1)
                            spaces()
                            if (consume(']')) break
                            if (!consume(',')) invalid()
                        }
                        entries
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
