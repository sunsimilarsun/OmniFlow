package dev.omniflow.omniflow

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.Proxy
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Explicit V2 context namespace. Credentials never enter DownloadRequest.data, logs or backup. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object MediaPrivateRequestContext {
    private const val ALIAS = "omniflow.media.request-context.v1"
    private val names = setOf("User-Agent", "Referer", "Origin", "Cookie")
    class Value(val url: String, val headers: Map<String, String>) {
        override fun toString() = "PrivateMediaContext"
    }
    internal interface Codec { fun seal(bytes: ByteArray): ByteArray; fun open(bytes: ByteArray): ByteArray }
    internal var testCodec: Codec? = null
    private val codec get() = testCodec ?: object : Codec {
        private fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
        override fun seal(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key()); iv + doFinal(bytes)
        }
        override fun open(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            require(bytes.size in 29..32768)
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            doFinal(bytes.copyOfRange(12, bytes.size))
        }
    }
    fun sanitize(url: String, headers: Map<String, String>): Map<String, String> {
        require(MediaSourcePolicy.safeHttpUrl(url) != null)
        require(headers.keys.all { it in names })
        return headers.toMap().also { clean -> clean.forEach { (name, value) ->
            val max = when(name) { "Cookie" -> 4096; "Referer" -> 2048; "Origin" -> 2048; else -> 384 }
            require(value.length in 1..max && value.none { it.code < 32 || it.code == 127 })
            if (name != "User-Agent") require(url.startsWith("https://", true))
            if (name == "Referer") require(value.startsWith("https://") && MediaSourcePolicy.safeHttpUrl(value) != null)
            if (name == "Origin") require(value.startsWith("https://") && origin(value)?.removeSuffix("/") == value)
        } }
    }
    fun id(url: String, headers: Map<String, String>): String {
        val clean = sanitize(url, headers)
        if (clean == MediaSourcePolicy.safeHeaders(url, clean)) return MediaResourceIdentity.id(url, clean)
        return MediaResourceIdentity.sha256("private-v2\u0000" + url + "\u0000" + clean.entries.sortedBy { it.key }
            .joinToString("\n") { it.key + ":" + it.value })
    }
    private fun file(context: Context, id: String): AtomicFile {
        require(id.matches(Regex("[a-f0-9]{64}")))
        val directory = File(context.noBackupFilesDir, "media_request_contexts").apply { check(isDirectory || mkdirs()) }
        return AtomicFile(File(directory, "$id.bin"))
    }
    @Synchronized fun save(context: Context, url: String, headers: Map<String, String>): String {
        val clean = sanitize(url, headers); val id = id(url, clean)
        runCatching { load(context, id) }.getOrNull()?.let { if (it.url == url && it.headers == clean) return id }
        val bytes = JSONObject().put("url", url).put("headers", JSONObject(clean)).toString().toByteArray(Charsets.UTF_8)
        val sealed = try { codec.seal(bytes) } catch (_: Exception) { throw MediaTransferException("CONTEXT_PERSIST_FAILED") }
            finally { bytes.fill(0) }
        val target = file(context, id); val output = target.startWrite()
        try { output.write(sealed); target.finishWrite(output); File(target.baseFile.path + ".required").writeText("1") }
        catch (error: Exception) { target.failWrite(output); throw MediaTransferException("CONTEXT_PERSIST_FAILED") }
        return id
    }
    @Synchronized fun load(context: Context, id: String): Value? {
        val target = file(context, id)
        if (!target.baseFile.exists()) {
            if (File(target.baseFile.path + ".required").exists()) throw MediaTransferException("AUTH_REFRESH_REQUIRED")
            return null
        }
        return try {
            val bytes = codec.open(target.readFully())
            val obj = try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
            val url = obj.getString("url"); val raw = obj.getJSONObject("headers")
            val headers = sanitize(url, raw.keys().asSequence().associateWith { raw.getString(it) })
            if (id(url, headers) != id) throw IOException()
            Value(url, headers)
        } catch (_: Exception) { throw MediaTransferException("AUTH_REFRESH_REQUIRED") }
    }
    @Synchronized fun remove(context: Context, id: String) {
        val target = file(context, id); target.delete(); File(target.baseFile.path + ".required").delete()
    }

    internal class Hop { var left = false }
    internal var testFactory: ((Value, TransferListener?) -> HttpDataSource.Factory)? = null
    private val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).cache(null).proxy(Proxy.NO_PROXY)
        .followSslRedirects(false).connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .dns(object : Dns { override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { ips ->
            if (ips.any { !publicAddress(it) }) throw IOException("UNSUPPORTED_URI")
        } })
        .build()
    internal fun factory(value: Value, listener: TransferListener? = null, base: OkHttpClient = client,
                         publicOnly: Boolean = true): HttpDataSource.Factory {
        testFactory?.let { return it(value, listener) }
        return OkHttpDataSource.Factory(scopedClient(value, base, publicOnly)).apply { if (listener != null) setTransferListener(listener) }
    }
    internal fun scopedClient(value: Value, base: OkHttpClient = client, publicOnly: Boolean = true): OkHttpClient {
        sanitize(value.url, value.headers)
        val root = origin(value.url) ?: throw MediaTransferException("UNSUPPORTED_URI")
        fun check(url: HttpUrl) {
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || (root.startsWith("https://") && !url.isHttps))
                throw MediaTransferException("UNSUPPORTED_URI")
            if (publicOnly && (url.host.contains(':') || url.host.all { it.isDigit() || it == '.' }) &&
                !publicAddress(InetAddress.getByName(url.host))) throw MediaTransferException("UNSUPPORTED_URI")
        }
        return base.newBuilder().cookieJar(CookieJar.NO_COOKIES).cache(null).followSslRedirects(false)
            .addInterceptor { chain -> check(chain.request().url); chain.proceed(chain.request().newBuilder().tag(Hop::class.java, Hop()).build()) }
            .addNetworkInterceptor { chain ->
                val original = chain.request(); check(original.url)
                val hop = original.tag(Hop::class.java) ?: Hop().apply { left = true }
                if (origin(original.url.toString()) != root) hop.left = true
                val request = original.newBuilder()
                (names + setOf("Authorization", "Proxy-Authorization")).forEach(request::removeHeader)
                if (!hop.left) value.headers.forEach { (name, content) -> request.header(name, content) }
                val response = chain.proceed(request.build())
                if (response.code in setOf(300, 301, 302, 303, 307, 308)) try {
                    response.header("Location")?.let { original.url.resolve(it) }?.let(::check)
                } catch (error: IOException) { response.close(); throw error }
                response
            }.build()
    }
    private fun origin(raw: String): String? = try {
        val uri = URI(raw); val scheme = uri.scheme.lowercase(Locale.ROOT); val host = uri.host.lowercase(Locale.ROOT)
        val port = if (uri.port < 0 || uri.port == if (scheme == "https") 443 else 80) "" else ":${uri.port}"
        "$scheme://$host$port/"
    } catch (_: Exception) { null }
    private fun publicAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val b = ip.address.map { it.toInt() and 255 }
        return if (b.size == 4) b[0] in 1..223 && b[0] !in setOf(10, 127) &&
            !(b[0] == 100 && b[1] in 64..127) && !(b[0] == 169 && b[1] == 254) &&
            !(b[0] == 172 && b[1] in 16..31) && !(b[0] == 192 && (b[1] == 168 || b[1] == 0 || b[1] == 88 && b[2] == 99)) &&
            !(b[0] == 198 && (b[1] in 18..19 || b[1] == 51 && b[2] == 100)) && !(b[0] == 203 && b[1] == 0 && b[2] == 113)
        else (b[0] and 224) == 32 && !(b[0] == 32 && b[1] == 1 && b[2] == 13 && b[3] == 184)
    }
}
