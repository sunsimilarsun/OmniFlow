package dev.omniflow.omniflow

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Explicit user-initiated, small HTTPS-only response check.
 *
 * The socket's DNS resolver itself enforces public addresses. No proxy,
 * redirects, cookies, authentication or arbitrary page-controlled headers.
 * Never run from WebView callbacks or the main thread.
 */
class MediaProbeVerifier {
    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = InetAddress.getAllByName(hostname).toList()
                    if (addresses.isEmpty() ||
                        addresses.any { !MediaProbePolicy.isPublicAddress(it) }) {
                        throw UnknownHostException("Non-public destination denied")
                    }
                    return addresses
                }
            })
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun verify(rawUrl: String, safeHeaders: Map<String, String>): MediaProbePolicy.Result {
        val url = MediaSniffer.safeHttpUrl(rawUrl)
        if (url == null || !MediaProbePolicy.canProbe(url)) {
            return MediaProbePolicy.Result(null, "只允许标准端口的公网 HTTPS 媒体探测")
        }
        val headers = safeHeaders.filter { (key, value) ->
            key in setOf("User-Agent", "Referer") &&
                value.length in 1..384 && value.none { it.code < 32 || it.code == 127 } &&
                (key != "Referer" || value.startsWith("https://"))
        }
        return try {
            val head = request(url, headers, "HEAD", false)
            if (head.status in 300..399) {
                MediaProbePolicy.Result(null, "HTTP ${head.status} 重定向（未自动跟随）", head.status)
            } else if (head.status in 400..499 && head.status !in setOf(405, 406)) {
                MediaProbePolicy.Result(null, "HTTP ${head.status}：可能需要网站授权", head.status)
            } else if (head.status >= 500 && head.status != 501) {
                MediaProbePolicy.Result(null, "HTTP ${head.status}：服务器拒绝", head.status)
            } else {
                val type = head.type.orEmpty().substringBefore(';').lowercase()
                if (head.status !in setOf(405, 406, 501) &&
                    (type == "text/html" || type == "application/json")) {
                    MediaProbePolicy.Result(null, "服务器返回网页或 JSON，不是媒体", head.status)
                } else {
                    // HEAD cannot tell HLS master from media playlist. Range GET
                    // reads at most 2 KiB, even if the server ignores Range.
                    val sample = request(url, headers, "GET", true)
                    if (sample.status !in setOf(200, 206)) {
                        MediaProbePolicy.Result(null, "HTTP ${sample.status}：读取媒体头失败", sample.status)
                    } else {
                        val finding = MediaProbePolicy.classify(sample.type ?: head.type, sample.bytes)
                        if (finding != null) MediaProbePolicy.Result(
                            finding.kind, finding.evidence, sample.status, finding.playlistType
                        ) else MediaProbePolicy.Result(
                            null, "响应内容不匹配常见媒体签名", sample.status
                        )
                    }
                }
            }
        } catch (_: Exception) {
            MediaProbePolicy.Result(null, "探测失败或安全策略拒绝（DNS/TLS/网络）")
        }
    }

    private data class ResponseSample(
        val status: Int,
        val type: String?,
        val bytes: ByteArray = ByteArray(0)
    )

    private fun request(
        url: String, headers: Map<String, String>, method: String, sample: Boolean
    ): ResponseSample {
        val builder = Request.Builder().url(url).method(method, null)
            .header("Cache-Control", "no-store")
        if (sample) builder.header("Range", "bytes=0-${MediaProbePolicy.MAX_RESPONSE_BYTES - 1}")
        for ((key, value) in headers) builder.header(key, value)
        return client.newCall(builder.build()).execute().use { response ->
            val bytes = if (sample && response.code in setOf(200, 206)) {
                val body = response.body
                if (body == null) ByteArray(0) else {
                    body.byteStream().use { input ->
                        val buffer = ByteArray(MediaProbePolicy.MAX_RESPONSE_BYTES)
                        var used = 0
                        while (used < buffer.size) {
                            val n = input.read(buffer, used, buffer.size - used)
                            if (n <= 0) break
                            used += n
                        }
                        buffer.copyOf(used)
                    }
                }
            } else ByteArray(0)
            ResponseSample(response.code, response.header("Content-Type"), bytes)
        }
    }
}
