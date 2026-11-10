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
    // Fixed public V1 codes from Media 28951cba/docs/contracts/media-handoff-v1.md, plus the
    // original Browser fixture codes. Do not display arbitrary receiver-provided reason text.
    private val reasonCodes = setOf("invalid_request", "unsupported_version", "unsupported_operation",
        "unsupported_media", "permission_denied", "needs_login_context", "protected_content",
        "link_expired", "unavailable", "user_cancelled", "busy", "storage_unavailable",
        "request_too_large", "unsupported_uri", "context_unsupported", "uri_permission_required",
        "idempotency_conflict", "request_in_progress", "storage_error", "prepare_failed", "empty_resource",
        "not_vod", "auth_refresh_required", "low_space", "waiting_wifi", "content_changed",
        "unverifiable_resume", "range_unsupported", "range_not_satisfiable", "invalid_content_range",
        "http_encoding_unsupported", "network_error", "network_timeout", "offline_incomplete",
        "drm_unsupported", "tracks_unavailable", "prepare_timeout", "background_start_restricted",
        "http_error", "task_paused", "task_failed", "throttled", "result_unknown", "playback_unavailable",
        "aes128_key_invalid", "aes128_layout_unsupported", "aes128_manifest_invalid", "aes128_limit_exceeded",
        "encryption_unsupported", "refresh_required")
    private val reconciliationReasons = setOf("result_unknown", "request_in_progress", "idempotency_conflict")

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

    enum class ReceiptState { ACCEPTED, REUSED, REJECTED, UNKNOWN_RESULT }

    /**
     * Media's wire status rejected does not always prove that durable work was never started.
     * Keep the existing request ID pending for uncertain/in-progress/conflicting attempts; no retry
     * is performed here. This pure function is the same policy used by the Android result adapter.
     */
    fun receiptState(receipt: Receipt, activityResultOk: Boolean): ReceiptState = when {
        receipt.reason in reconciliationReasons -> ReceiptState.UNKNOWN_RESULT
        receipt.status != "rejected" && !activityResultOk -> ReceiptState.UNKNOWN_RESULT
        receipt.status == "accepted" -> ReceiptState.ACCEPTED
        receipt.status == "reused" -> ReceiptState.REUSED
        receipt.status == "rejected" -> ReceiptState.REJECTED
        else -> ReceiptState.UNKNOWN_RESULT
    }

    fun receiptMessage(receipt: Receipt, state: ReceiptState): String = when (state) {
        ReceiptState.ACCEPTED -> if (receipt.reason == "playback_unavailable")
            "Media 已接受保存任务，但播放器或任务页面未能打开；请到 Media 查看已有任务，不要重复提交"
            else "Media 已接受任务；这不代表下载已完成。可关闭 Browser，任务由 Media 负责"
        ReceiptState.REUSED -> when (receipt.reason) {
            "playback_unavailable" -> "Media 已复用已有任务，但播放器或任务页面未能打开；请到 Media 查看已有任务，不要重复提交"
            "refresh_required" -> "Media 已保留原任务，但旧缓存需要重新保存；请到 Media 下载页查看说明并选择重新保存，没有自动删除旧数据或开始播放"
            "task_paused" -> "Media 已复用暂停的任务，没有自动继续下载；请到 Media 下载页明确继续"
            "task_failed" -> "Media 已复用已有失败任务，没有新建完整下载；请到 Media 下载页检查后重试"
            else -> "Media 已复用已有任务或资源；请在 Media 查看实际状态"
        }
        ReceiptState.REJECTED -> rejectionMessage(receipt.reason)
        ReceiptState.UNKNOWN_RESULT -> if (receipt.reason in reconciliationReasons) rejectionMessage(receipt.reason)
            else "未收到可验证的 Media 回执，任务状态未知；请先查看 Media，不要重复提交"
    }

    fun rejectionMessage(reason: String?): String = when (reason) {
        "unsupported_version" -> "Media 不支持 V1 交接协议，请更新 Media"
        "unsupported_operation" -> "当前 Media 尚不支持此操作"
        "unsupported_media", "unsupported_uri" -> "当前 Media 不支持此媒体类型或地址，请返回原网页检查资源"
        "invalid_request", "request_too_large" -> "Media 拒绝了请求格式或大小，未接受本次请求"
        "permission_denied", "uri_permission_required" -> "Media 所需权限未获准或文件授权已失效，请在 Media 重新授权"
        "needs_login_context", "context_unsupported" -> "资源需要当前不支持的访问上下文，请留在网页播放；Browser 未导出登录凭据"
        "protected_content", "drm_unsupported" -> "此内容受到保护，当前不支持下载；不会导出密钥或绕过保护"
        "aes128_key_invalid" -> "标准 AES-128 的密钥响应无效，Media 未能完成保存准备；可返回网页刷新资源后重试"
        "aes128_layout_unsupported" -> "此 AES-128 清单的分片布局尚不支持保存或合并，可以继续播放"
        "aes128_manifest_invalid" -> "此 AES-128 清单不完整或声明无效，未满足保存条件"
        "aes128_limit_exceeded" -> "AES-128 清单大小、分片或不同密钥数量超过当前保存上限，可以继续播放"
        "encryption_unsupported" -> "此清单使用的加密方式或密钥格式尚不支持保存，请继续在可用播放器中播放"
        "link_expired", "auth_refresh_required" -> "媒体链接或授权需要刷新，请在原网页重新播放并发现资源"
        "user_cancelled" -> "已取消 Media 操作"
        "busy", "throttled" -> "Media 当前繁忙或达到并发上限，未接受本次请求；请勿反复新建任务"
        "storage_unavailable", "storage_error" -> "Media 的存储或请求记录不可用，请先在 Media 检查存储"
        "low_space" -> "Media 的可用空间不足，请清理空间后再由用户继续"
        "waiting_wifi" -> "Media 正在等待符合设置的 Wi-Fi，本次尚未接受或加入后台队列；请连接非计费 Wi-Fi，或在 Media 明确修改网络设置"
        "not_vod" -> "资源没有完整的点播结束边界，当前不能保存为完整离线媒体；可尝试仅播放"
        "empty_resource" -> "源站返回了空媒体内容，未创建可播放的保存任务"
        "prepare_failed", "tracks_unavailable" -> "Media 未能准备可保存的资源或轨道，请在原网页检查资源或尝试仅播放"
        "prepare_timeout" -> "Media 准备资源或轨道超时，请先查看 Media 状态后再操作"
        "content_changed", "unverifiable_resume" -> "资源版本已变化或无法确认与旧缓存一致；Media 没有拼接不确定的旧数据，请到下载页检查"
        "range_unsupported", "range_not_satisfiable", "invalid_content_range", "http_encoding_unsupported" ->
            "源站的范围响应或传输编码不满足安全保存条件，请到 Media 查看详情"
        "network_error", "network_timeout", "http_error" -> "Media 的网络请求失败或超时，请检查网络和资源状态"
        "offline_incomplete" -> "Media 的现有离线记录缺少缓存片段，请到下载页检查，不能视为完整离线"
        "refresh_required" -> "Media 的旧任务或缓存需要重新保存，请到下载页查看说明并选择重新保存；旧数据仍保留"
        "background_start_restricted" -> "Android 当前限制启动后台任务，请在可见的 Media 页面中继续操作"
        "playback_unavailable" -> "Media 暂时无法打开播放器或媒体库，请从 Media 主页检查"
        "result_unknown" -> "Media 可能已保存任务，但回执尚未确认；已保留原请求编号，请先查看 Media 下载页，不要新建重复请求"
        "request_in_progress" -> "相同请求仍在 Media 处理中；已保留原请求编号，请等待并查看 Media，不会自动重发"
        "idempotency_conflict" -> "Media 已记录同一请求编号的其他内容；已保留原编号，请先核对原任务，不要直接新建重复下载"
        else -> "Media 拒绝或暂时无法处理本次请求"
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
