package dev.omniflow.omniflow

import java.net.URI
import java.security.MessageDigest

/**
 * Public Core/Media wire contract. This file has no Android or Media3 types.
 * Public visibility is intentional: Kotlin internal symbols are not accessible
 * to an independently compiled Gradle module.
 */
object MediaCapabilityProtocolV1 {
    const val VERSION = 1
    const val MAX_REQUEST_ID_LENGTH = 96
    const val MAX_IDEMPOTENCY_KEY_LENGTH = 128
    const val MAX_URL_LENGTH = 8192
    const val MAX_ARGUMENTS = 12

    object Capability {
        const val PLAY = "media.play"
        const val DOWNLOAD = "media.download"
        const val LIBRARY = "media.library"
        const val SAVED_CANDIDATES = "media.saved_candidates"
        val all: Set<String> = setOf(PLAY, DOWNLOAD, LIBRARY, SAVED_CANDIDATES)
    }

    object Code {
        const val OK = "OK"
        const val ACCEPTED = "ACCEPTED"
        const val ALREADY_IN_PROGRESS = "ALREADY_IN_PROGRESS"
        const val ALREADY_COMPLETE = "ALREADY_COMPLETE"
        const val UNKNOWN_CAPABILITY = "UNKNOWN_CAPABILITY"
        const val UNSUPPORTED_VERSION = "UNSUPPORTED_VERSION"
        const val MODULE_NOT_INSTALLED = "MODULE_NOT_INSTALLED"
        const val MODULE_DISABLED = "MODULE_DISABLED"
        const val MODULE_INCOMPATIBLE = "MODULE_INCOMPATIBLE"
        const val INVALID_ARGUMENTS = "INVALID_ARGUMENTS"
        const val INVALID_URL = "INVALID_URL"
        const val UNSUPPORTED_MEDIA_TYPE = "UNSUPPORTED_MEDIA_TYPE"
        const val USER_CONFIRMATION_REQUIRED = "USER_CONFIRMATION_REQUIRED"
        const val IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT"
        const val PERMISSION_DENIED = "PERMISSION_DENIED"
        const val USER_CANCELLED = "USER_CANCELLED"
        const val TASK_NOT_FOUND = "TASK_NOT_FOUND"
        const val NO_MEDIA_SESSION = "NO_MEDIA_SESSION"
        const val SESSION_ERROR = "SESSION_ERROR"
        const val ACTIVITY_UNAVAILABLE = "ACTIVITY_UNAVAILABLE"
        const val EXTERNAL_APP_REQUIRED = "EXTERNAL_APP_REQUIRED"
        const val BUSY = "BUSY"
        const val THROTTLED = "THROTTLED"
        const val LOW_SPACE = "LOW_SPACE"
        const val STATUS_UNKNOWN = "STATUS_UNKNOWN"
        const val EXECUTION_FAILED = "EXECUTION_FAILED"
        const val HOST_DETACHED = "HOST_DETACHED"
    }

    enum class Outcome(val wire: String) {
        ACCEPTED("accepted"),
        COMPLETED("completed"),
        REJECTED("rejected"),
        UNKNOWN("unknown")
    }

    data class Request(
        val schemaVersion: Int,
        val requestId: String,
        val capabilityId: String,
        val idempotencyKey: String? = null,
        val arguments: Map<String, Any?> = emptyMap()
    ) {
        fun toWire(): Map<String, Any?> = linkedMapOf(
            "schemaVersion" to schemaVersion,
            "requestId" to requestId,
            "capabilityId" to capabilityId,
            "idempotencyKey" to idempotencyKey,
            "arguments" to arguments
        )
    }

    data class RequestParseResult(val request: Request?, val errorCode: String?) {
        val valid: Boolean get() = request != null && errorCode == null
    }

    /**
     * requestId correlates one RPC attempt. idempotencyKey stays constant across
     * retries. Media must persist key + fingerprint + receipt before ACKing a
     * mutation. Same key/same fingerprint replays the result; same key/different
     * fingerprint returns IDEMPOTENCY_CONFLICT.
     */
    data class Receipt(
        val requestId: String,
        val capabilityId: String,
        val idempotencyKey: String?,
        val code: String,
        val outcome: Outcome,
        val retryable: Boolean = false,
        val data: Map<String, Any?> = emptyMap(),
        val message: String? = null
    ) {
        fun toWire(): Map<String, Any?> {
            val ok = outcome == Outcome.ACCEPTED || outcome == Outcome.COMPLETED
            return linkedMapOf(
                "schemaVersion" to VERSION,
                "requestId" to requestId,
                "capabilityId" to capabilityId,
                "idempotencyKey" to idempotencyKey,
                "ok" to ok,
                "code" to code,
                "outcome" to outcome.wire,
                "retryable" to retryable,
                "data" to if (ok) data else emptyMap<String, Any?>(),
                "message" to message
            )
        }
    }

    private val envelopeKeys = setOf(
        "schemaVersion", "requestId", "capabilityId", "idempotencyKey", "arguments"
    )
    private val mediaKinds = setOf("HLS", "DASH", "VIDEO", "AUDIO", "UNKNOWN")
    private val requestIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,95}")
    private val idempotencyPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val opaqueIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")

    fun parseRequest(raw: Any?): RequestParseResult {
        val map = raw as? Map<*, *> ?: return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        if (map.keys.any { it !is String || it !in envelopeKeys }) {
            return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        }
        val version = exactInt(map["schemaVersion"])
            ?: return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        val requestId = map["requestId"] as? String
            ?: return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        val capabilityId = map["capabilityId"] as? String
            ?: return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        val idempotencyKey = when (val value = map["idempotencyKey"]) {
            null -> null
            is String -> value
            else -> return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        }
        val rawArguments = map["arguments"] as? Map<*, *>
            ?: return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        if (rawArguments.keys.any { it !is String }) {
            return RequestParseResult(null, Code.INVALID_ARGUMENTS)
        }
        val args = rawArguments.entries.associate { it.key as String to it.value }
        val request = Request(version, requestId, capabilityId, idempotencyKey, args)
        val error = validateRequest(request)
        return RequestParseResult(if (error == null) request else null, error)
    }

    /** Returns null only if the complete capability-specific request is valid. */
    fun validateRequest(request: Request): String? {
        if (request.schemaVersion != VERSION) return Code.UNSUPPORTED_VERSION
        if (!requestIdPattern.matches(request.requestId)) return Code.INVALID_ARGUMENTS
        if (request.capabilityId !in Capability.all) return Code.UNKNOWN_CAPABILITY
        if (request.idempotencyKey != null &&
            !idempotencyPattern.matches(request.idempotencyKey)) return Code.INVALID_ARGUMENTS
        val args = request.arguments
        if (args.size > MAX_ARGUMENTS) return Code.INVALID_ARGUMENTS

        val allowed = when (request.capabilityId) {
            Capability.PLAY -> setOf("url", "offlineTaskId", "kind", "title", "userAgent",
                "refererOrigin", "playlistToken")
            Capability.DOWNLOAD -> setOf("action", "url", "kind", "title", "userAgent",
                "refererOrigin", "confirmed", "taskId")
            Capability.LIBRARY -> setOf("action", "taskId", "mediaRef")
            Capability.SAVED_CANDIDATES -> setOf("url", "kind", "limit", "cursor")
            else -> return Code.UNKNOWN_CAPABILITY
        }
        if (args.keys.any { it !in allowed }) return Code.INVALID_ARGUMENTS
        if (!optionalText(args, "title", 512) || !optionalText(args, "userAgent", 384) ||
            !optionalText(args, "cursor", 256)) return Code.INVALID_ARGUMENTS
        if (!optionalOpaqueId(args, "taskId") || !optionalOpaqueId(args, "offlineTaskId") ||
            !optionalOpaqueId(args, "playlistToken") || !optionalOpaqueId(args, "mediaRef")) {
            return Code.INVALID_ARGUMENTS
        }
        if (args.containsKey("kind") &&
            ((args["kind"] as? String)?.let { it in mediaKinds } != true)) {
            return Code.INVALID_ARGUMENTS
        }
        if (args.containsKey("refererOrigin") && !validRefererOrigin(args["refererOrigin"])) {
            return Code.INVALID_ARGUMENTS
        }

        when (request.capabilityId) {
            Capability.PLAY -> {
                val url = args["url"]
                val offlineId = args["offlineTaskId"]
                // Exactly one identity: do not silently choose between a
                // signed network URL and an unrelated stored task.
                if ((url == null) == (offlineId == null)) return Code.INVALID_ARGUMENTS
                if (url != null && !validHttpUrl(url)) return Code.INVALID_URL
                if (request.idempotencyKey == null) return Code.INVALID_ARGUMENTS
                if (url == null && (args.containsKey("refererOrigin") ||
                        args.containsKey("userAgent"))) return Code.INVALID_ARGUMENTS
                if (args.containsKey("refererOrigin") && url != null &&
                    !isHttpsUrl(url as String)) return Code.INVALID_ARGUMENTS
            }
            Capability.DOWNLOAD -> {
                val action = args["action"] as? String ?: return Code.INVALID_ARGUMENTS
                when (action) {
                    "start" -> {
                        if (!validHttpUrl(args["url"])) return Code.INVALID_URL
                        if (args["confirmed"] != true) return Code.USER_CONFIRMATION_REQUIRED
                        if (args.containsKey("taskId") || request.idempotencyKey == null) {
                            return Code.INVALID_ARGUMENTS
                        }
                        if (args.containsKey("refererOrigin") &&
                            !isHttpsUrl(args["url"] as String)) return Code.INVALID_ARGUMENTS
                    }
                    "pause", "resume", "retry", "cancel" -> {
                        if (!validOpaqueId(args["taskId"]) || request.idempotencyKey == null) {
                            return Code.INVALID_ARGUMENTS
                        }
                        if (args.keys.any { it in setOf("url", "kind", "title", "userAgent",
                                "refererOrigin", "confirmed") }) return Code.INVALID_ARGUMENTS
                    }
                    "status" -> {
                        if (!validOpaqueId(args["taskId"]) || request.idempotencyKey != null) {
                            return Code.INVALID_ARGUMENTS
                        }
                        if (args.keys.any { it != "action" && it != "taskId" }) {
                            return Code.INVALID_ARGUMENTS
                        }
                    }
                    else -> return Code.INVALID_ARGUMENTS
                }
            }
            Capability.LIBRARY -> {
                if (args["action"] != "open" || request.idempotencyKey == null) {
                    return Code.INVALID_ARGUMENTS
                }
                if (args.containsKey("taskId") && args.containsKey("mediaRef")) {
                    return Code.INVALID_ARGUMENTS
                }
            }
            Capability.SAVED_CANDIDATES -> {
                if (!validHttpUrl(args["url"])) return Code.INVALID_URL
                if (request.idempotencyKey != null) return Code.INVALID_ARGUMENTS
                if (args.containsKey("limit")) {
                    val limit = exactInt(args["limit"]) ?: return Code.INVALID_ARGUMENTS
                    if (limit !in 1..50) return Code.INVALID_ARGUMENTS
                }
            }
        }
        return null
    }

    /**
     * Strict success-payload allowlists. Media implementations must not return
     * signed URLs, request headers, cache paths, tokens or arbitrary metadata.
     * The gateway converts malformed provider receipts to MODULE_INCOMPATIBLE.
     */
    fun validReceiptData(capabilityId: String, data: Map<String, Any?>): Boolean {
        if (data.size > 8) return false
        fun safeText(value: Any?, max: Int): Boolean =
            value is String && value.length in 1..max &&
                value.none { it.code < 32 || it.code == 127 }
        fun optionalId(key: String): Boolean =
            !data.containsKey(key) || validOpaqueId(data[key])
        fun optionalValue(key: String, values: Set<String>): Boolean =
            !data.containsKey(key) || data[key] in values
        fun optionalLong(key: String): Boolean {
            if (!data.containsKey(key)) return true
            val v = data[key] as? Number ?: return false
            val n = v.toLong()
            return n >= 0 && v.toDouble() == n.toDouble()
        }
        return when (capabilityId) {
            Capability.PLAY -> data.keys.all {
                it in setOf("operationId", "sessionId", "mediaRef", "state")
            } && optionalId("operationId") && optionalId("sessionId") &&
                optionalId("mediaRef") &&
                optionalValue("state", setOf("queued", "opening", "playing", "unknown"))
            Capability.DOWNLOAD -> data.keys.all {
                it in setOf("taskId", "taskState", "cacheEvidence",
                    "bytesDownloaded", "bytesTotal", "retryAfterMs")
            } && optionalId("taskId") &&
                optionalValue("taskState", setOf(
                    "queued", "running", "paused", "completed", "failed", "unknown"
                )) && optionalValue("cacheEvidence", setOf("complete", "partial", "unknown")) &&
                optionalLong("bytesDownloaded") && optionalLong("bytesTotal") &&
                optionalLong("retryAfterMs")
            Capability.LIBRARY -> data.keys.all {
                it in setOf("opened", "targetId")
            } && (!data.containsKey("opened") || data["opened"] is Boolean) &&
                optionalId("targetId")
            Capability.SAVED_CANDIDATES -> {
                if (data.keys.any { it !in setOf("matches", "nextCursor", "hasMore") } ||
                    (data.containsKey("hasMore") && data["hasMore"] !is Boolean) ||
                    (data.containsKey("nextCursor") && !safeText(data["nextCursor"], 256))) {
                    false
                } else {
                    val matches = data["matches"]
                    if (matches == null) !data.containsKey("matches")
                    else matches is List<*> && matches.size <= 50 && matches.all { item ->
                        val entry = item as? Map<*, *> ?: return@all false
                        entry.keys.all {
                            it in setOf("taskId", "matchType", "taskState",
                                "cacheEvidence", "kind", "title")
                        } &&
                        validOpaqueId(entry["taskId"]) &&
                        entry["matchType"] in setOf("exact", "possible") &&
                        (!entry.containsKey("taskState") ||
                            entry["taskState"] in setOf("queued", "running", "paused",
                                "completed", "failed", "unknown")) &&
                        (!entry.containsKey("cacheEvidence") ||
                            entry["cacheEvidence"] in setOf("complete", "partial", "unknown")) &&
                        (!entry.containsKey("kind") || entry["kind"] in mediaKinds) &&
                        (!entry.containsKey("title") || safeText(entry["title"], 512))
                    }
                }
            }
            else -> false
        }
    }

    /** Stable fingerprint excluding per-attempt requestId and idempotencyKey. */
    fun fingerprint(request: Request): String {
        val error = validateRequest(request)
        require(error == null) { error ?: Code.INVALID_ARGUMENTS }
        val canonical = buildString {
            appendPart(request.schemaVersion.toString())
            appendPart(request.capabilityId)
            for ((key, value) in request.arguments.toSortedMap()) {
                appendPart(key)
                appendPart(canonicalValue(value))
            }
        }
        val bytes = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun StringBuilder.appendPart(value: String) {
        append(value.length).append(':').append(value).append(';')
    }

    private fun canonicalValue(value: Any?): String = when (value) {
        is String -> "S:" + value
        is Boolean -> "B:" + value
        is Number -> "N:" + (exactInt(value) ?: value.toLong())
        else -> throw IllegalArgumentException(Code.INVALID_ARGUMENTS)
    }

    private fun optionalText(args: Map<String, Any?>, key: String, max: Int): Boolean {
        if (!args.containsKey(key)) return true
        val value = args[key] as? String ?: return false
        return value.length in 1..max && value.none { it.code < 32 || it.code == 127 }
    }

    private fun optionalOpaqueId(args: Map<String, Any?>, key: String): Boolean =
        !args.containsKey(key) || validOpaqueId(args[key])

    private fun validOpaqueId(value: Any?): Boolean =
        value is String && opaqueIdPattern.matches(value)

    private fun validRefererOrigin(value: Any?): Boolean {
        val raw = value as? String ?: return false
        if (raw.length !in 1..512 || raw.any { it.code < 32 || it.code == 127 }) return false
        return try {
            val uri = URI(raw)
            uri.scheme?.equals("https", ignoreCase = true) == true &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawPath == "/" && uri.rawQuery == null && uri.rawFragment == null &&
                uri.port != 0 && uri.port <= 65535
        } catch (_: Exception) { false }
    }

    private fun validHttpUrl(value: Any?): Boolean {
        val raw = value as? String ?: return false
        if (raw.length !in 1..MAX_URL_LENGTH || raw.any { it.code <= 32 || it.code == 127 }) {
            return false
        }
        return try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawFragment == null && uri.port != 0 && uri.port <= 65535
        } catch (_: Exception) { false }
    }

    private fun isHttpsUrl(raw: String): Boolean = try {
        URI(raw).scheme?.equals("https", ignoreCase = true) == true
    } catch (_: Exception) { false }

    private fun exactInt(value: Any?): Int? {
        if (value !is Number) return null
        val asLong = value.toLong()
        if (value.toDouble() != asLong.toDouble() ||
            asLong < Int.MIN_VALUE || asLong > Int.MAX_VALUE) return null
        return asLong.toInt()
    }
}
