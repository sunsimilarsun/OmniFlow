package dev.omniflow.omniflow

import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Browser-owned bounded verifier shared by automatic and explicit checks.
 * Sampling uses HEAD and a small GET; explicit saving uses one bounded full HLS GET.
 * Both retain the shared request/deadline/redirect budget.
 * It is never a WebView request proxy and never fetches keys, segments or credentials.
 */
class MediaProbeVerifier private constructor(private val testOrigins: Set<String>, private val dnsResolver: BrowserBoundedDns,
                                             private val fullManifestForSave: Boolean) {
    constructor() : this(emptySet(), BrowserBoundedDns.shared, false)

    /** Stops an active socket as well as preventing the next HEAD/GET/redirect exchange. */
    class Cancellation {
        @Volatile var isCancelled: Boolean = false
            private set
        private val calls = mutableSetOf<Call>()

        @Synchronized fun cancel() {
            isCancelled = true
            calls.forEach(Call::cancel)
            calls.clear()
        }

        @Synchronized internal fun attach(call: Call): Boolean {
            if (isCancelled) { call.cancel(); return false }
            calls += call
            return true
        }

        @Synchronized internal fun detach(call: Call) { calls -= call }
    }

    private val testHosts = testOrigins.mapNotNull { runCatching { URI(it).host }.getOrNull() }.toSet()
    private val clientPrototype by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private fun clientFor(deadline: Long): OkHttpClient = clientPrototype.newBuilder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = dnsResolver.lookup(hostname, deadline)
                if (addresses.any { !MediaProbePolicy.isPublicAddress(it) &&
                        !(hostname in testHosts && it.isLoopbackAddress) })
                    throw UnknownHostException("Non-public destination denied")
                return addresses
            }
        }).build()

    fun verify(rawUrl: String, safeHeaders: Map<String, String>,
               cancellation: Cancellation? = null): MediaProbePolicy.Result {
        val url = MediaSniffer.safeHttpUrl(rawUrl)
        if (url == null || !MediaProbePolicy.canProbe(url))
            return MediaProbePolicy.Result(null, "仅验证有效的 HTTP(S) 媒体地址", state = MediaSniffer.Status.UNSUPPORTED)
        if (!permits.tryAcquire())
            return MediaProbePolicy.Result(null, "探测并发已满，请待当前验证结束")
        val budget = Budget(cancellation)
        try {
            if (Thread.currentThread().isInterrupted || cancellation?.isCancelled == true)
                return failure("媒体验证已取消", budget)
            val current = url
            val client = clientFor(budget.deadline)
            var headers = MediaRequestContext.safeHeaders(safeHeaders)
            if (!current.startsWith("https://", true)) headers = headers.filterKeys { it != "Referer" }
            // HEAD being unsupported, forbidden, or wrong about MIME never proves GET is unusable.
            if (!fullManifestForSave) {
                try { request(current, headers, "HEAD", budget, client) }
                    catch (error: UnsafeDestination) { throw error }
                    catch (error: BudgetExceeded) { throw error }
                    catch (_: IOException) { null }
            }
            // GET starts from the original URL: servers may route HEAD differently.
            val sample = request(current, headers, "GET", budget, client)
            if (sample.unsupportedEncoding) return failure(
                "服务器响应使用未支持的内容编码，无法完整检查保存清单；可以继续播放", budget)
            if (sample.code !in setOf(200, 206)) {
                val state = when (sample.code) {
                    404, 410 -> MediaSniffer.Status.EXPIRED
                    401, 403 -> MediaSniffer.Status.NEEDS_CONTEXT
                    else -> MediaSniffer.Status.UNVERIFIED
                }
                val reason = when (state) {
                    MediaSniffer.Status.EXPIRED -> "HTTP ${sample.code}：资源不存在或链接已过期"
                    MediaSniffer.Status.NEEDS_CONTEXT -> "HTTP ${sample.code}：可能需要登录、来源请求头或新的临时链接"
                    else -> "HTTP ${sample.code}：当前未能验证媒体"
                }
                return MediaProbePolicy.Result(null, reason, sample.code, state = state,
                    requestCount = budget.exchanges, bytesRead = budget.bytes)
            }
            val finding = MediaProbePolicy.classify(sample.type, sample.bytes)
                ?: return failure("响应不是已支持的媒体类型；也可能是登录页面", budget,
                    if (sample.type.orEmpty().startsWith("text/html", true)) MediaSniffer.Status.NEEDS_CONTEXT
                    else MediaSniffer.Status.UNSUPPORTED, sample.code)
            val manifest = when (finding.kind) {
                "HLS" -> BrowserMediaManifest.parseHls(sample.url,
                    sample.bytes.toString(Charsets.UTF_8), sample.complete).let { parsed ->
                    if (fullManifestForSave && parsed.needsFullReadForSave)
                        parsed.copy(needsFullReadForSave = false, note = "服务器未返回完整 HLS 清单，本次未保存；可刷新网页后重试或继续播放")
                    else parsed
                }
                "DASH" -> BrowserMediaManifest.parseDash(sample.bytes.toString(Charsets.UTF_8), sample.complete)
                else -> null
            }
            val protection = if (finding.kind in setOf("VIDEO", "AUDIO")) scanProtectionBoxes(sample.bytes) else 0
            val state = when {
                manifest?.protectedContent == true || protection > 0 -> MediaSniffer.Status.PROTECTED
                manifest?.supported == false || protection < 0 -> MediaSniffer.Status.UNSUPPORTED
                manifest?.standardEncryption == true -> MediaSniffer.Status.ENCRYPTED
                else -> MediaSniffer.Status.VERIFIED
            }
            return MediaProbePolicy.Result(finding.kind,
                manifest?.note ?: if (state == MediaSniffer.Status.PROTECTED) "媒体头包含保护信息；保留网页播放"
                else if (protection < 0) "媒体容器元数据超过解析上限，尚不能确认保护状态"
                else finding.evidence + "；仅验证响应头/有限样本，不保证长期或完整播放",
                sample.code, manifest?.type ?: finding.playlistType, state,
                finalUrl = sample.url, mimeType = canonicalMime(finding.kind, sample.type),
                sizeBytes = if (finding.kind in setOf("VIDEO", "AUDIO")) sample.totalBytes else null,
                manifest = manifest, requestCount = budget.exchanges, bytesRead = budget.bytes,
                effectiveHeaders = MediaRequestContext.safeHeaders(sample.headers))
        } catch (_: BudgetExceeded) {
            return failure(if (cancellation?.isCancelled == true || Thread.currentThread().isInterrupted)
                "媒体验证已取消" else "媒体验证达到时间、跳转或请求上限", budget)
        } catch (_: UnsafeDestination) {
            return failure("目标或跳转不符合验证范围；不验证私网或 HTTPS 降级地址", budget, MediaSniffer.Status.UNSUPPORTED)
        } catch (_: Exception) {
            return failure(if (cancellation?.isCancelled == true || Thread.currentThread().isInterrupted)
                "媒体验证已取消" else "验证未完成（网络、DNS、TLS 或超时）；可稍后重试", budget)
        } finally { permits.release() }
    }

    private fun failure(reason: String, budget: Budget, state: MediaSniffer.Status = MediaSniffer.Status.UNVERIFIED,
                        status: Int? = null) = MediaProbePolicy.Result(null, reason, status,
        state = state, requestCount = budget.exchanges, bytesRead = budget.bytes)

    private class Budget(val cancellation: Cancellation?) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MediaProbePolicy.TOTAL_TIMEOUT_MS)
        var exchanges = 0
        var redirects = 0
        var bytes = 0
        fun remaining(): Long = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
    }
    private class BudgetExceeded : IOException()
    private class UnsafeDestination : IOException()
    private data class Sample(val code: Int, val type: String?, val bytes: ByteArray,
        val url: String, val headers: Map<String, String>, val complete: Boolean, val totalBytes: Long?,
        val unsupportedEncoding: Boolean = false)

    private fun request(initial: String, initialHeaders: Map<String, String>, method: String, budget: Budget,
                        client: OkHttpClient): Sample {
        var current = initial
        var headers = initialHeaders
        while (true) {
            if (Thread.currentThread().isInterrupted || budget.cancellation?.isCancelled == true || budget.remaining() <= 0 ||
                budget.exchanges >= MediaProbePolicy.MAX_EXCHANGES) throw BudgetExceeded()
            val parsed = URI(current)
            if (parsed.host in testHosts && MediaRequestContext.origin(current) !in testOrigins) throw UnsafeDestination()
            if (MediaSniffer.safeHttpUrl(current) == null) throw UnsafeDestination()
            // OkHttp bypasses Dns for IP literals. Apply the same policy here before opening a socket.
            val literal = parsed.host.removePrefix("[").removeSuffix("]")
            if (literal.contains(':') || literal.all { it.isDigit() || it == '.' }) {
                val addresses = if (literal.contains(':')) dnsResolver.lookup(literal, budget.deadline) else {
                    val octets = literal.split('.')
                    if (octets.size != 4 || octets.any { it.length !in 1..3 || it.toIntOrNull() !in 0..255 })
                        throw UnsafeDestination() // Reject ambiguous numeric names; never perform hidden blocking DNS.
                    listOf(InetAddress.getByAddress(octets.map { it.toInt().toByte() }.toByteArray()))
                }
                if (addresses.any { address -> !MediaProbePolicy.isPublicAddress(address) &&
                    !(MediaRequestContext.origin(current) in testOrigins && address.isLoopbackAddress) })
                    throw UnsafeDestination()
            }
            val builder = Request.Builder().url(current).method(method, null)
                .header("Cache-Control", "no-store").header("Accept-Encoding", "identity")
            if (method == "GET" && !fullManifestForSave)
                builder.header("Range", "bytes=0-${MediaProbePolicy.MAX_RESPONSE_BYTES - 1}")
            for ((key, value) in headers) builder.header(key, value)
            val call = client.newCall(builder.build())
            call.timeout().timeout(minOf(5000L, maxOf(1L, budget.remaining())), TimeUnit.MILLISECONDS)
            if (budget.cancellation?.attach(call) == false) throw BudgetExceeded()
            budget.exchanges++
            try { call.execute().use { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    // Do not let close() drain a redirect body to keep the connection reusable.
                    call.cancel()
                    // HEAD redirects are hints only. Only the GET redirect chain is verified.
                    if (method == "HEAD") return Sample(response.code, response.header("Content-Type"),
                        ByteArray(0), current, headers, false, null)
                    if (++budget.redirects > MediaProbePolicy.MAX_REDIRECTS) throw BudgetExceeded()
                    val location = response.header("Location") ?: throw UnsafeDestination()
                    val next = MediaSniffer.safeHttpUrl(URI(current).resolve(location).toASCIIString())
                        ?: throw UnsafeDestination()
                    if (current.startsWith("https://", true) && !next.startsWith("https://", true)) throw UnsafeDestination()
                    headers = MediaRequestContext.forRedirect(headers, current, next)
                    current = next
                } else {
                    val encoding = response.header("Content-Encoding").orEmpty().trim()
                    if (encoding.isNotEmpty() && !encoding.equals("identity", true)) {
                        call.cancel()
                        return Sample(response.code, response.header("Content-Type"), ByteArray(0), current,
                            headers, false, null, unsupportedEncoding = true)
                    }
                    val body = response.body
                    var used = 0
                    var ended = false
                    val buffer = ByteArray(if (method == "GET" && response.code in setOf(200, 206))
                        if (fullManifestForSave) BrowserMediaManifest.MAX_MANIFEST_BYTES + 1
                        else MediaProbePolicy.MAX_RESPONSE_BYTES else 0)
                    var readLimit = minOf(buffer.size, MediaProbePolicy.MAX_RESPONSE_BYTES)
                    if (buffer.isNotEmpty()) {
                        body.byteStream().use { input ->
                            try {
                                while (used < readLimit) {
                                    if (budget.remaining() <= 0 || Thread.currentThread().isInterrupted ||
                                        budget.cancellation?.isCancelled == true) throw BudgetExceeded()
                                    val count = input.read(buffer, used, readLimit - used)
                                    if (count < 0) { ended = true; break }
                                    if (count == 0) break
                                    used += count; budget.bytes += count
                                    // Saving may read the whole HLS text; large videos retain the small sample cap.
                                    // One extra byte distinguishes exactly 2 MiB at EOF from an oversized manifest.
                                    if (fullManifestForSave && used == MediaProbePolicy.MAX_RESPONSE_BYTES &&
                                        MediaProbePolicy.classify(response.header("Content-Type"), buffer.copyOf(used))?.kind == "HLS")
                                        readLimit = buffer.size
                                }
                            } finally {
                                // Cancel BEFORE InputStream.close/Response.close: OkHttp may otherwise
                                // drain unread bytes for connection reuse when the server ignores Range.
                                // TCP/Okio may already have prefetched bytes; the application sample is capped.
                                if (!ended) call.cancel()
                            }
                        }
                    } else call.cancel() // Error/HEAD bodies are not needed and must not be drained either.
                    val contentLength = response.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
                    val range = response.header("Content-Range")?.let {
                        Regex("bytes 0-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE).matchEntire(it.trim())
                    }
                    val rangeEnd = range?.groupValues?.get(1)?.toLongOrNull()
                    val rangeTotal = range?.groupValues?.get(2)?.toLongOrNull()
                    val total = when {
                        response.code == 200 -> contentLength
                        response.code == 206 && rangeEnd != null && rangeTotal != null &&
                            rangeEnd >= 0 && rangeTotal > rangeEnd -> rangeTotal
                        else -> null
                    }
                    val complete = method == "GET" &&
                        if (response.code == 206) total != null && total == used.toLong() && rangeEnd == total - 1 &&
                            (contentLength == null || contentLength == used.toLong())
                        else (contentLength == null && ended) || contentLength == used.toLong()
                    return Sample(response.code, response.header("Content-Type"), buffer.copyOf(used),
                        current, headers, complete, total)
                }
            } } finally { budget.cancellation?.detach(call) }
        }
    }

    /** 1=known protection, 0=none in this bounded sample, -1=parser budget exhausted. */
    private fun scanProtectionBoxes(bytes: ByteArray): Int {
        val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "moof", "traf", "mvex", "udta", "meta", "stsd")
        val markers = setOf("pssh", "sinf", "encv", "enca", "tenc")
        var inspected = 0
        fun readUnsigned(offset: Int, size: Int): Long = (0 until size).fold(0L) { n, i ->
            (n shl 8) + (bytes[offset + i].toInt() and 255)
        }
        fun scan(start: Int, end: Int, depth: Int): Int {
            if (depth > 8) return -1
            var offset = start
            while (offset + 8 <= end) {
                if (++inspected > 512) return -1
                var size = readUnsigned(offset, 4)
                val kind = bytes.copyOfRange(offset + 4, offset + 8).toString(Charsets.US_ASCII)
                var header = 8
                if (size == 1L) {
                    if (offset + 16 > end) return 0
                    size = readUnsigned(offset + 8, 8); header = 16
                }
                if (size == 0L) size = (end - offset).toLong()
                if (size < header || size > Long.MAX_VALUE - offset) return 0
                if (kind in markers) return 1
                val declaredEnd = offset + size
                val boundedEnd = minOf(declaredEnd, end.toLong()).toInt()
                if (kind in containers) {
                    val skip = when (kind) { "meta" -> 4; "stsd" -> 8; else -> 0 }
                    val result = scan(offset + header + skip, boundedEnd, depth + 1)
                    if (result != 0) return result
                }
                if (declaredEnd > end) break // Truncated large mdat/container: never search arbitrary payload bytes.
                offset = declaredEnd.toInt()
            }
            return 0
        }
        return scan(0, bytes.size, 0)
    }

    private fun canonicalMime(kind: String, type: String?): String? {
        val raw = type.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
        return when (kind) {
            "HLS" -> "application/vnd.apple.mpegurl"
            "DASH" -> "application/dash+xml"
            "VIDEO" -> if (raw.startsWith("video/")) raw else "video/mp4"
            "AUDIO" -> if (raw.startsWith("audio/")) raw else "audio/mpeg"
            else -> null
        }
    }

    companion object {
        private val permits = Semaphore(MediaProbePolicy.MAX_CONCURRENT)
        fun forSaving(): MediaProbeVerifier = MediaProbeVerifier(emptySet(), BrowserBoundedDns.shared, true)
        /** Internal test seam, not a user preference or a runtime capability. Exact loopback origins only. */
        internal fun forLocalTests(vararg origins: String, dnsResolver: BrowserBoundedDns = BrowserBoundedDns.shared,
                                   forSaving: Boolean = false): MediaProbeVerifier {
            require(origins.isNotEmpty() && origins.all {
                val uri = URI(it)
                uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost", "[::1]") &&
                    uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                    (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
            })
            return MediaProbeVerifier(origins.mapNotNull(MediaRequestContext::origin).toSet(), dnsResolver, forSaving)
        }
    }
}
