package dev.omniflow.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.Dispatcher
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.HttpUrl
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** In-memory streaming only. A new session cannot inherit another candidate's credentials. */
@OptIn(UnstableApi::class)
internal class MediaTrialHttp(
    private val resourceOrigin: String,
    private val headers: Map<String, String>,
    base: OkHttpClient = publicClient,
    private val publicTargetsOnly: Boolean = true
) : AutoCloseable {
    internal class HopScope { var leftOrigin = false }
    private val cleanup = ioCloser.reserve()
    val client: OkHttpClient = try { base.newBuilder()
        .dispatcher(Dispatcher()).connectionPool(ConnectionPool())
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .retryOnConnectionFailure(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            checkTarget(chain.request().url)
            chain.proceed(chain.request().newBuilder().tag(HopScope::class.java, HopScope()).build())
        }
        .addNetworkInterceptor { chain ->
            val original = chain.request()
            checkTarget(original.url)
            val scope = original.tag(HopScope::class.java) ?: HopScope().apply { leftOrigin = true }
            val same = origin(original.url.toString()) == resourceOrigin
            if (!same) scope.leftOrigin = true
            val next = original.newBuilder()
            // Never trust additional headers from manifests, DataSpecs or an HTTP redirect.
            for (name in listOf("Cookie", "Authorization", "Proxy-Authorization", "Referer", "Origin", "User-Agent"))
                next.removeHeader(name)
            if (same && !scope.leftOrigin) headers.forEach { (name, value) ->
                if (name in setOf("User-Agent", "Cookie", "Referer", "Origin") &&
                    (name == "User-Agent" || original.url.isHttps)) next.header(name, value)
            }
            val response = chain.proceed(next.build())
            // Network interceptors run after connection. Validate Location now, before
            // OkHttp is allowed to open the next hop (including IP-literal redirects).
            if (response.code in setOf(300, 301, 302, 303, 307, 308)) {
                try { response.header("Location")?.let { original.url.resolve(it) }?.let(::checkTarget) }
                catch (error: IOException) { response.close(); throw error }
            }
            response
        }.build() } catch (error: RuntimeException) {
            cleanup.close { }
            throw error
        }

    private fun checkTarget(target: HttpUrl) {
        if (cleanup.isClosing) throw IOException("Playback session is closed")
        if (target.username.isNotEmpty() || target.password.isNotEmpty()) throw IOException("URL credentials are not supported")
        if (resourceOrigin.startsWith("https://") && !target.isHttps) throw IOException("HTTPS playback cannot downgrade")
        val host = target.host
        // OkHttp can bypass custom DNS for IP literals. Reject these before connecting.
        if (publicTargetsOnly && (host.contains(':') || host.all { it in '0'..'9' || it == '.' }) &&
            !publicAddress(InetAddress.getByName(host))) throw IOException("Public target required")
    }

    fun factory() = OkHttpDataSource.Factory(client)
    override fun close() {
        // TLS socket close may write close_notify. Both cancellation and pool eviction are IO.
        cleanup.close {
            try { client.dispatcher.cancelAll() }
            finally {
                try { client.connectionPool.evictAll() }
                finally { client.dispatcher.executorService.shutdown() }
            }
        }
    }

    internal fun awaitClosed(timeout: Long, unit: TimeUnit) = cleanup.await(timeout, unit)

    companion object {
        private val ioCloser = MediaTrialIoCloser()
        private val dnsWorkers = ThreadPoolExecutor(0, 2, 10, TimeUnit.SECONDS, SynchronousQueue<Runnable>(),
            { task -> Thread(task, "media-trial-dns").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
        private val boundedDns = object : Dns {
          override fun lookup(hostname: String): List<InetAddress> {
            val pending = try { dnsWorkers.submit<List<InetAddress>> { InetAddress.getAllByName(hostname).toList() } }
                catch (_: RuntimeException) { throw UnknownHostException("DNS busy") }
            try {
                return pending.get(2500, TimeUnit.MILLISECONDS).also { resolved ->
                    if (resolved.isEmpty() || resolved.any { !publicAddress(it) }) throw UnknownHostException("Public address required")
                }
            } catch (_: Exception) { throw UnknownHostException("DNS unavailable or disallowed") }
            finally { pending.cancel(true) }
          }
        }
        private val publicClient = OkHttpClient.Builder()
            .dns(boundedDns).proxy(Proxy.NO_PROXY).protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            // Playback may legitimately keep one progressive response open for hours.
            // The player owner limits initial preparation; stalled reads still time out.
            .callTimeout(0, TimeUnit.SECONDS).followSslRedirects(false).build()

        internal fun origin(raw: String): String? = try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
            if (scheme !in setOf("http", "https") || host.isNullOrBlank() || uri.rawUserInfo != null || uri.port > 65535) null
            else {
                val port = if (uri.port < 0 || uri.port == if (scheme == "https") 443 else 80) "" else ":${uri.port}"
                "$scheme://${if (host.contains(':')) "[$host]" else host}$port/"
            }
        } catch (_: Exception) { null }

        internal fun publicAddress(ip: InetAddress): Boolean {
            if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return false
            val b = ip.address.map { it.toInt() and 255 }
            return when (b.size) {
                4 -> {
                    val a = b[0]; val c = b[1]; val d = b[2]
                    a in 1..223 && a !in setOf(10, 127) && !(a == 100 && c in 64..127) &&
                        !(a == 169 && c == 254) && !(a == 172 && c in 16..31) &&
                        !(a == 192 && (c == 168 || c == 0 || (c == 88 && d == 99))) &&
                        !(a == 198 && (c in 18..19 || (c == 51 && d == 100))) && !(a == 203 && c == 0 && d == 113)
                }
                16 -> (b[0] and 224) == 32 && !(b[0] == 32 && b[1] == 1 && b[2] == 13 && b[3] == 184)
                else -> false
            }
        }
    }
}
