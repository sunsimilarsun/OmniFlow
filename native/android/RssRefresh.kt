package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

internal class RssNetworkFailure(val code: String, val retryMillis: Long = 0) : IOException(code)

/** HTTPS-only, no credentials, no proxy, DNS-pinned TLS and per-hop SSRF checks. */
internal object RssNetwork {
    const val MAX_BYTES = 512 * 1024
    private fun publicIp(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
            ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val b = ip.address.map { it.toInt() and 255 }
        if (ip is Inet4Address && b.size == 4) {
            val a = b[0]; val c = b[1]; val d = b[2]; val e = b[3]
            return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
                (a == 100 && c in 64..127) ||
                (a == 169 && c == 254) ||
                (a == 172 && c in 16..31) ||
                (a == 192 && c == 168) ||
                (a == 192 && c == 0 && d in listOf(0, 2)) ||
                (a == 192 && c == 88 && d == 99) ||
                (a == 198 && c in 18..19) ||
                (a == 198 && c == 51 && d == 100) ||
                (a == 203 && c == 0 && d == 113) ||
                (a == 192 && c == 0 && d == 0 && e == 0))
        }
        if (ip is Inet6Address && b.size == 16) {
            if ((b[0] and 0xe0) != 0x20) return false
            if (b[0] == 0x20 && b[1] == 0x02) return false // 6to4
            if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0)
                return false // Teredo
            if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8)
                return false // documentation
            return true
        }
        return false
    }

    fun checkAddress(ip: InetAddress): Boolean = publicIp(ip)

    private fun resolve(host: String): InetAddress {
        val task = FutureTask { InetAddress.getAllByName(host) }
        Thread(task, "rss-dns-check").apply { isDaemon = true }.start()
        val addresses = try { task.get(5, TimeUnit.SECONDS).toList() }
            catch (_: TimeoutException) { task.cancel(true); throw RssNetworkFailure("DNS_TIMEOUT") }
            catch (_: Exception) { task.cancel(true); throw RssNetworkFailure("DNS_FAILED") }
        if (addresses.isEmpty() || addresses.any { !publicIp(it) })
            throw RssNetworkFailure("SSRF_BLOCKED")
        return addresses.first()
    }

    private class PinnedTls(private val hostname: String, private val address: InetAddress) : SSLSocketFactory() {
        private val tls = SSLSocketFactory.getDefault() as SSLSocketFactory
        override fun getDefaultCipherSuites(): Array<String> = tls.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = tls.supportedCipherSuites
        private fun checked(host: String?, port: Int): Socket {
            if (!hostname.equals(host, ignoreCase = true) || port != 443)
                throw IOException("PINNED_ADDRESS_MISMATCH")
            val raw = Socket()
            try {
                raw.connect(InetSocketAddress(address, 443), 5_000)
                return tls.createSocket(raw, hostname, 443, true)
            } catch (error: Exception) {
                raw.close()
                throw error
            }
        }
        override fun createSocket(host: String?, port: Int): Socket = checked(host, port)
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
            checked(host, port)
        override fun createSocket(host: InetAddress?, port: Int): Socket {
            if (host != address) throw IOException("PINNED_ADDRESS_MISMATCH")
            return checked(hostname, port)
        }
        override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket {
            if (host != address) throw IOException("PINNED_ADDRESS_MISMATCH")
            return checked(hostname, port)
        }
        override fun createSocket(socket: Socket?, host: String?, port: Int, autoClose: Boolean): Socket {
            if (!hostname.equals(host, ignoreCase = true) || port != 443 ||
                socket?.inetAddress != address) throw IOException("PINNED_ADDRESS_MISMATCH")
            return tls.createSocket(socket, hostname, 443, autoClose)
        }
    }

    /** Strict bounded decoding; response Content-Type overrides the XML prolog. */
    fun decodeResponse(bytes: ByteArray, contentType: String, kind: String): String {
        if (bytes.size > MAX_BYTES) throw RssNetworkFailure("TOO_LARGE")
        val declared = if (kind == "rss") {
            val prolog = String(bytes.take(256).toByteArray(), Charsets.ISO_8859_1)
            Regex("""<\?xml\b[^>]{0,200}\bencoding\s*=\s*["']([A-Za-z0-9_-]+)["']""",
                RegexOption.IGNORE_CASE).find(prolog)?.groupValues?.get(1).orEmpty()
        } else ""
        val header = Regex("""charset\s*=\s*["']?([A-Za-z0-9_-]+)""",
            RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.get(1).orEmpty()
        val bom = if (bytes.size >= 2 && bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xfe.toByte()) "utf-16le"
            else if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() &&
                bytes[1] == 0xff.toByte()) "utf-16be"
            else ""
        val requested = header.ifBlank { declared }.ifBlank { bom }.lowercase()
        val encoding = when (requested) {
            "", "utf-8", "utf8" -> Charsets.UTF_8
            "gbk", "gb2312", "gb18030" -> java.nio.charset.Charset.forName("GB18030")
            "iso-8859-1", "latin1" -> Charsets.ISO_8859_1
            "utf-16", "utf-16le" -> Charsets.UTF_16LE
            "utf-16be" -> Charsets.UTF_16BE
            else -> throw RssNetworkFailure("ENCODING_UNSUPPORTED")
        }
        val text = try {
            encoding.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) { throw RssNetworkFailure("ENCODING_INVALID") }
        return text.removePrefix("\uFEFF")
    }

    /** Fetches only public HTTPS; no XML external loads or scripts. */
    fun fetch(source: RssSubscription): String {
        var uri = RssDomain.publicHttps(source.endpoint)
        for (redirect in 0..2) {
            if (Thread.currentThread().isInterrupted) throw RssNetworkFailure("CANCELLED")
            val ip = resolve(uri.host)
            val connection = try {
                (uri.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    instanceFollowRedirects = false
                    useCaches = false
                    requestMethod = "GET"
                    setRequestProperty("Accept",
                        if (source.kind == "rss") "application/rss+xml,application/atom+xml,application/xml,text/xml"
                        else "application/json")
                    setRequestProperty("Accept-Encoding", "identity")
                    sslSocketFactory = PinnedTls(uri.host, ip)
                }
            } catch (_: Exception) { throw RssNetworkFailure("NETWORK_FAILED") }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    if (redirect == 2) throw RssNetworkFailure("REDIRECT_LIMIT")
                    val location = connection.getHeaderField("Location")
                        ?: throw RssNetworkFailure("REDIRECT_INVALID")
                    uri = try { RssDomain.publicHttps(uri.resolve(location).toASCIIString()) }
                        catch (_: Exception) { throw RssNetworkFailure("REDIRECT_BLOCKED") }
                    continue
                }
                if (status == 429) throw RssNetworkFailure("RATE_LIMITED", 15 * 60_000)
                if (status == 401 || status == 403) throw RssNetworkFailure("AUTH_REQUIRED")
                if (status !in 200..299) throw RssNetworkFailure(
                    if (status >= 500) "SERVER_ERROR" else "HTTP_ERROR")
                val mime = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val xml = source.kind == "rss"
                if (xml && mime !in setOf("application/rss+xml","application/atom+xml",
                        "application/xml","text/xml","text/plain","application/rdf+xml") ||
                    !xml && mime != "application/json" && !mime.endsWith("+json"))
                    throw RssNetworkFailure("CONTENT_TYPE")
                if (connection.contentLengthLong > MAX_BYTES) throw RssNetworkFailure("TOO_LARGE")
                val data = ByteArrayOutputStream()
                connection.inputStream.use { stream ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (Thread.currentThread().isInterrupted)
                            throw RssNetworkFailure("CANCELLED")
                        val n = stream.read(buffer)
                        if (n < 0) break
                        if (data.size() + n > MAX_BYTES) throw RssNetworkFailure("TOO_LARGE")
                        data.write(buffer, 0, n)
                    }
                }
                return decodeResponse(data.toByteArray(),
                    connection.contentType.orEmpty(), source.kind)
            } catch (error: RssNetworkFailure) {
                throw error
            } catch (_: Exception) { throw RssNetworkFailure("NETWORK_FAILED") }
            finally { connection.disconnect() }
        }
        throw RssNetworkFailure("REDIRECT_LIMIT")
    }

    /** Only a scalar, bounded dotted path is permitted; never eval user scripts. */
    fun extractApiMetric(raw: String, path: String): String {
        val parsed: Any = try { JSONObject(raw) }
            catch (_: Exception) {
                try { JSONArray(raw) } catch (_: Exception) { throw RssNetworkFailure("JSON_INVALID") }
            }
        var cursor: Any? = parsed
        for (part in path.split('.')) {
            cursor = when (cursor) {
                is JSONObject -> if (cursor.has(part)) cursor.opt(part) else null
                is JSONArray -> {
                    val array = cursor as JSONArray
                    part.toIntOrNull()?.let { index ->
                        if (index in 0 until array.length()) array.opt(index) else null }
                }
                else -> null
            }
            if (cursor == null || cursor == JSONObject.NULL) throw RssNetworkFailure("METRIC_NOT_FOUND")
        }
        if (cursor is JSONObject || cursor is JSONArray) throw RssNetworkFailure("METRIC_NOT_SCALAR")
        return cursor.toString().take(256)
    }
}

/** One finite refresh flight across UI and Core-hosted jobs; no process-start polling. */
internal object RssRefresh {
    private val busy = AtomicBoolean(false)
    fun isBusy() = busy.get()

    fun run(context: Context, token: String,
            fetch: (RssSubscription) -> String = RssNetwork::fetch) {
        if (!busy.compareAndSet(false, true)) return
        try {
            val store = RssStateStore(context.applicationContext)
            val config = store.config()
            val current = System.currentTimeMillis()
            val cache = store.cache()
            val manual = token.startsWith("manual_")
            val chosen = config.sources.filter { source ->
                (token == source.id || token.startsWith("manual_") ||
                    token.startsWith("auto_")) &&
                (manual || source.refreshMinutes != 0) &&
                (cache.status[source.id]?.let { status ->
                    // Abandoned inFlight checkpoints may retry after a minute
                    // rather than remaining blocked for the full source interval.
                    val interval = if (manual || status.inFlight) 60_000L
                        else source.refreshMinutes * 60_000L
                    current >= status.attemptedAt + interval &&
                        current >= status.retryAt
                } ?: true)
            }.sortedBy { cache.status[it.id]?.attemptedAt ?: 0L }.take(8)
            val deadline = System.currentTimeMillis() + 90_000L
            for (source in chosen) {
                if (Thread.currentThread().isInterrupted || System.currentTimeMillis() > deadline) break
                val attempted = System.currentTimeMillis()
                store.markStart(source.id, attempted)
                try {
                    val body = fetch(source)
                    val articles = if (source.kind == "rss") RssDomain.decodeFeed(source, body) else null
                    val value = if (source.kind == "api") RssNetwork.extractApiMetric(body, source.metricPath)
                        else null
                    if (Thread.currentThread().isInterrupted) throw RssNetworkFailure("CANCELLED")
                    store.finish(source, articles, value, "", 0, System.currentTimeMillis())
                } catch (error: RssNetworkFailure) {
                    store.finish(source, null, null, error.code,
                        System.currentTimeMillis() + maxOf(60_000L, error.retryMillis),
                        System.currentTimeMillis())
                } catch (error: RssDomainFailure) {
                    store.finish(source, null, null, error.code,
                        System.currentTimeMillis() + 5 * 60_000L,
                        System.currentTimeMillis())
                } catch (_: Exception) {
                    store.finish(source, null, null, "REFRESH_FAILED",
                        System.currentTimeMillis() + 60_000L,
                        System.currentTimeMillis())
                }
            }
        } finally { busy.set(false) }
    }
}
