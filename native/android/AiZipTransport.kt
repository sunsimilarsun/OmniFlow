package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.net.SocketTimeoutException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal data class AiZipConfig(
    val origin: String, val endpoint: String, val model: String,
    val temperature: Double, val maxTokens: Int, val timeoutSeconds: Int
)

/** Strict HTTPS-only OpenAI-compatible Chat Completions endpoint. */
internal object AiZipEndpoint {
    fun validateOrigin(value: String) {
        val uri = try { URI(value) } catch (_: Exception) { throw AiZipFailure("INVALID_ORIGIN") }
        if (uri.scheme?.lowercase(Locale.ROOT) != "https" ||
            uri.host.isNullOrBlank() || uri.userInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawPath !in listOf(null, "", "/") ||
            value != origin(uri)) throw AiZipFailure("INVALID_ORIGIN")
    }

    private fun origin(uri: URI): String {
        val authority = uri.rawAuthority ?: throw AiZipFailure("INVALID_ENDPOINT")
        // Java URI has normalized IPv6 brackets; strip the default HTTPS port.
        val normalized = if (uri.port == 443) authority.removeSuffix(":443") else authority
        return "https://" + normalized.lowercase(Locale.ROOT)
    }

    fun fromSettings(settings: JSONObject): AiZipConfig {
        val raw = settings.optString("baseUrl", "")
        val model = settings.optString("model", "").trim()
        if (raw.isBlank() || raw.length > 2048 || model.isEmpty() ||
            model.length > 128 || model.contains('\r') || model.contains('\n'))
            throw AiZipFailure("INVALID_MODEL_SETTINGS")
        val uri = try { URI(raw.trim()) } catch (_: Exception) { throw AiZipFailure("INVALID_ENDPOINT") }
        if (uri.scheme?.lowercase(Locale.ROOT) != "https" || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawAuthority.isNullOrEmpty()) throw AiZipFailure("INVALID_ENDPOINT")
        val temp = try { settings.getDouble("temperature") } catch (_: Exception) {
            throw AiZipFailure("INVALID_MODEL_SETTINGS")
        }
        val tokens = settings.optInt("maxTokens", 0)
        val timeout = settings.optInt("timeoutSeconds", 0)
        if (!temp.isFinite() || temp !in 0.0..2.0 ||
            tokens !in 1..32768 || timeout !in 5..300)
            throw AiZipFailure("INVALID_MODEL_SETTINGS")
        var path = uri.rawPath.orEmpty().trimEnd('/')
        if (!path.endsWith("/chat/completions")) {
            if (path.isEmpty()) path = "/v1"
            path += "/chat/completions"
        }
        val endpoint = try {
            URI("https", uri.rawAuthority, path, null, null).toASCIIString()
        } catch (_: Exception) { throw AiZipFailure("INVALID_ENDPOINT") }
        return AiZipConfig(origin(uri), endpoint, model, temp, tokens, timeout)
    }
}

internal class AiZipTransportFailure(val code: String) : IllegalStateException(code)

/**
 * One-shot cancellable SSE request. Never retries, follows redirects or exposes
 * provider response/error bodies to UI, logcat, history or telemetry.
 */
internal class AiZipTransport(
    private val openConnection: (String) -> HttpsURLConnection = {
        java.net.URL(it).openConnection() as HttpsURLConnection
    }
) {
    @Volatile private var cancelled = false
    @Volatile private var connection: HttpsURLConnection? = null

    fun cancel() {
        cancelled = true
        connection?.disconnect()
    }

    private fun checkActive() {
        if (cancelled || Thread.currentThread().isInterrupted)
            throw AiZipTransportFailure("CANCELLED")
    }

    fun complete(config: AiZipConfig, apiKey: String, messages: JSONArray,
                 onDelta: (String) -> Unit, maxTokensOverride: Int? = null): String {
        checkActive()
        if (apiKey.isBlank() || apiKey.contains('\r') || apiKey.contains('\n'))
            throw AiZipTransportFailure("KEY_MISSING")
        if (messages.length() == 0) throw AiZipTransportFailure("EMPTY_PROMPT")
        val conn = try {
            openConnection(config.endpoint)
        } catch (_: Exception) { throw AiZipTransportFailure("NETWORK_UNKNOWN") }
        connection = conn
        val accumulated = StringBuilder()
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = config.timeoutSeconds * 1000
            conn.readTimeout = config.timeoutSeconds * 1000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("Authorization", "Bearer " + apiKey)
            val payload = JSONObject()
                .put("model", config.model)
                .put("messages", messages)
                .put("temperature", config.temperature)
                .put("max_tokens", maxTokensOverride ?: config.maxTokens)
                .put("stream", true)
                .toString().toByteArray(Charsets.UTF_8)
            checkActive()
            conn.outputStream.use { output -> output.write(payload); output.flush() }
            checkActive()
            val status = conn.responseCode
            if (status != 200) {
                throw AiZipTransportFailure(when (status) {
                    401, 403 -> "INVALID_CREDENTIALS"
                    429 -> "RATE_LIMITED"
                    408, 504 -> "TIMEOUT_UNKNOWN"
                    in 300..399 -> "REDIRECT_REJECTED"
                    in 400..499 -> "INVALID_REQUEST"
                    in 500..599 -> "SERVER_UNKNOWN"
                    else -> "PROTOCOL_ERROR"
                })
            }
            val type = conn.contentType.orEmpty().lowercase(Locale.ROOT)
            if (!type.startsWith("text/event-stream"))
                throw AiZipTransportFailure("PROTOCOL_ERROR")
            var completed = false
            val data = StringBuilder()
            fun consumeEvent() {
                if (data.isEmpty()) return
                val raw = data.toString().trimEnd('\n')
                data.setLength(0)
                if (raw == "[DONE]") { completed = true; return }
                val event = try { JSONObject(raw) } catch (_: Exception) {
                    throw AiZipTransportFailure("PROTOCOL_ERROR")
                }
                if (event.has("error")) throw AiZipTransportFailure("PROVIDER_ERROR")
                val choice = event.optJSONArray("choices")?.optJSONObject(0)
                    ?: return // role-only and usage-only events are valid.
                val delta = choice.optJSONObject("delta")?.optString("content", "").orEmpty()
                if (delta.isNotEmpty()) {
                    if (accumulated.length + delta.length > 120000)
                        throw AiZipTransportFailure("RESPONSE_TOO_LARGE")
                    accumulated.append(delta)
                    onDelta(accumulated.toString())
                }
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    checkActive()
                    val line = reader.readLine() ?: break
                    if (line.length > 262144) throw AiZipTransportFailure("PROTOCOL_ERROR")
                    if (line.isEmpty()) {
                        consumeEvent()
                        if (completed) break
                    } else if (line.startsWith("data:")) {
                        data.append(line.substring(5).trimStart(' ')).append('\n')
                        if (data.length > 262144) throw AiZipTransportFailure("PROTOCOL_ERROR")
                    }
                }
            }
            checkActive()
            if (!completed) throw AiZipTransportFailure("STREAM_INCOMPLETE_UNKNOWN")
            return accumulated.toString()
        } catch (failure: AiZipTransportFailure) {
            throw failure
        } catch (_: SocketTimeoutException) {
            throw AiZipTransportFailure(if (cancelled) "CANCELLED" else "TIMEOUT_UNKNOWN")
        } catch (_: Exception) {
            throw AiZipTransportFailure(if (cancelled) "CANCELLED" else "NETWORK_UNKNOWN")
        } finally {
            conn.disconnect()
            if (connection === conn) connection = null
        }
    }
}
