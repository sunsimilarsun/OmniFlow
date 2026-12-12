package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Real JCE encryption and OkHttp redirect tests; AndroidKeyStore hardware is not emulated here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, instrumentedPackages = ["dev.omniflow.omniflow"])
class MediaPrivateRequestContextTest {
    private lateinit var app: Context
    private val ownedIds = linkedSetOf<String>()
    private val url = "https://cdn.example/video.m3u8?signature=synthetic-resource"
    private val headers = linkedMapOf(
        "User-Agent" to "synthetic-browser-agent",
        "Referer" to "https://page.example/watch?context=synthetic-private",
        "Origin" to "https://page.example",
        "Cookie" to "session=synthetic-cookie-value"
    )

    /** Same nonce/tag framing as production, using an independent JVM key provider. */
    private class JceCodec : MediaPrivateRequestContext.Codec {
        private val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "AES")
        override fun seal(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key)
            iv + doFinal(bytes)
        }
        override fun open(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            require(bytes.size >= 28)
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            doFinal(bytes.copyOfRange(12, bytes.size))
        }
    }

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        MediaPrivateRequestContext.testCodec = JceCodec()
        MediaPrivateRequestContext.testFactory = null
    }

    @After fun tearDown() {
        try { ownedIds.forEach { MediaPrivateRequestContext.remove(app, it) } }
        finally {
            MediaPrivateRequestContext.testCodec = null
            MediaPrivateRequestContext.testFactory = null
        }
    }

    private fun save(resource: String = url, context: Map<String, String> = headers): String {
        val id = MediaPrivateRequestContext.id(resource, context)
        ownedIds.add(id)
        assertEquals(id, MediaPrivateRequestContext.save(app, resource, context))
        return id
    }

    private fun ciphertext(id: String) = File(app.noBackupFilesDir, "media_request_contexts/$id.bin")

    private fun rejected(reason: String, action: () -> Unit) {
        try { action(); fail("Expected $reason") }
        catch (error: MediaTransferException) { assertEquals(reason, error.reason) }
    }

    private fun invalid(action: () -> Unit) {
        try { action(); fail("Expected invalid context") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun completeIdentityKeepsLegacyEquivalenceButIsolatesEveryEffectiveContextField() {
        val legacy = mapOf("User-Agent" to "UA", "Referer" to "https://page.example/")
        assertEquals(MediaResourceIdentity.id(url, legacy), MediaPrivateRequestContext.id(url, legacy))
        assertEquals(MediaResourceIdentity.id(url), MediaPrivateRequestContext.id(url, emptyMap()))
        val id = MediaPrivateRequestContext.id(url, headers)
        assertNotEquals(MediaResourceIdentity.id(url, headers), id)
        assertEquals(id, MediaPrivateRequestContext.id(url, headers.entries.reversed().associate { it.toPair() }))
        for ((name, replacement) in mapOf(
            "User-Agent" to "other-agent", "Cookie" to "session=other-account",
            "Referer" to "https://page.example/watch?context=other",
            "Origin" to "https://different-page.example"
        )) assertNotEquals(name, id, MediaPrivateRequestContext.id(url, headers + (name to replacement)))
        assertNotEquals(id, MediaPrivateRequestContext.id(url, headers - "Cookie"))
        assertNotEquals(id, MediaPrivateRequestContext.id(url.replace("synthetic-resource", "another-resource"), headers))
        assertNotEquals(id, MediaPrivateRequestContext.id(url.replace("cdn.example", "other.example"), headers))
        assertTrue(id.matches(Regex("[a-f0-9]{64}")))
        assertEquals(id, MediaResourceIdentity.owner(MediaResourceIdentity.key(id, url)))
    }

    @Test fun storedContextIsAuthenticatedCiphertextOutsideBackupAndRoundTripsExactHeaders() {
        val id = save()
        val file = ciphertext(id)
        assertTrue(file.isFile)
        assertTrue(file.canonicalPath.startsWith(app.noBackupFilesDir.canonicalPath + File.separator))
        val encrypted = file.readBytes()
        assertTrue(encrypted.size > 28)
        val text = encrypted.toString(Charsets.ISO_8859_1)
        for (secret in listOf(url) + headers.values) assertFalse(secret, text.contains(secret))
        val restored = requireNotNull(MediaPrivateRequestContext.load(app, id))
        assertEquals(url, restored.url)
        assertEquals(headers, restored.headers)
        assertEquals("PrivateMediaContext", restored.toString())
        assertEquals(id, save())
        assertArrayEquals("An identical context need not rewrite its ciphertext", encrypted, file.readBytes())
    }

    @Test fun damagedCiphertextWrongKeyAndMissingRequiredFileNeverReturnAnonymousContext() {
        val id = save()
        val file = ciphertext(id)
        val encrypted = file.readBytes()
        val changed = encrypted.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(changed)
        rejected("AUTH_REFRESH_REQUIRED") { MediaPrivateRequestContext.load(app, id) }
        file.writeBytes(encrypted)
        val correct = MediaPrivateRequestContext.testCodec
        MediaPrivateRequestContext.testCodec = JceCodec()
        rejected("AUTH_REFRESH_REQUIRED") { MediaPrivateRequestContext.load(app, id) }
        MediaPrivateRequestContext.testCodec = correct
        assertTrue(file.delete())
        rejected("AUTH_REFRESH_REQUIRED") { MediaPrivateRequestContext.load(app, id) }
        MediaPrivateRequestContext.remove(app, id)
        assertNull(MediaPrivateRequestContext.load(app, id))
    }

    @Test fun authenticatedBlobCannotBeRelabelledAsAnotherResourceOrAccount() {
        val first = save()
        val second = save(context = headers + ("Cookie" to "session=second-account"))
        ciphertext(second).writeBytes(ciphertext(first).readBytes())
        rejected("AUTH_REFRESH_REQUIRED") { MediaPrivateRequestContext.load(app, second) }
        assertEquals(headers, MediaPrivateRequestContext.load(app, first)?.headers)
    }

    @Test fun encryptionFailureDoesNotClaimToPersistAndHeaderOrUrlInjectionIsRejected() {
        MediaPrivateRequestContext.testCodec = object : MediaPrivateRequestContext.Codec {
            override fun seal(bytes: ByteArray): ByteArray = throw IOException("synthetic unavailable key")
            override fun open(bytes: ByteArray): ByteArray = throw IOException("synthetic unavailable key")
        }
        val id = MediaPrivateRequestContext.id(url, headers).also(ownedIds::add)
        rejected("CONTEXT_PERSIST_FAILED") { MediaPrivateRequestContext.save(app, url, headers) }
        assertFalse(ciphertext(id).exists())
        for (resource in listOf("blob:https://cdn.example/item", "file:///video.mp4", "https://user:password@cdn.example/x",
            "https://cdn.example/x#fragment", "https://cdn.example:0/x", "https://cdn.example/x\r\ninjected"))
            invalid { MediaPrivateRequestContext.id(resource, headers) }
        for (offered in listOf(headers + ("Authorization" to "secret"), headers + ("cookie" to "alias"),
            headers + ("Cookie" to "secret\nInjected: yes"), headers + ("Cookie" to "x".repeat(4097)),
            headers + ("Referer" to "http://page.example/"), headers + ("Origin" to "https://page.example/path")))
            invalid { MediaPrivateRequestContext.id(url, offered) }
        invalid { MediaPrivateRequestContext.id("http://cdn.example/x", headers) }
        assertEquals(mapOf("User-Agent" to "UA"), MediaPrivateRequestContext.sanitize("http://cdn.example/x", mapOf("User-Agent" to "UA")))
    }

    @Test fun httpsInterceptorRetainsOnlyExactOriginContextAndNeverRestoresAfterForeignHop() {
        val client = MediaPrivateRequestContext.scopedClient(MediaPrivateRequestContext.Value(url, headers), publicOnly = false)
        val hop = MediaPrivateRequestContext.Hop()
        val first = intercepted(client, "https://CDN.example:443/segment.ts", hop)
        headers.forEach { (name, value) -> assertEquals(value, first.header(name)) }
        assertNull(first.header("Authorization"))
        assertNull(first.header("Proxy-Authorization"))
        assertEquals("bytes=1-4", first.header("Range"))
        for (target in listOf("https://cdn.example:444/key", "https://cdn.example/returned")) {
            val sent = intercepted(client, target, hop)
            for (name in headers.keys + setOf("Authorization", "Proxy-Authorization")) assertNull(name, sent.header(name))
        }
        val child = intercepted(client, "https://other.example/child.m3u8", MediaPrivateRequestContext.Hop())
        headers.keys.forEach { assertNull(child.header(it)) }
        val noScope = intercepted(client, "https://cdn.example/key", null)
        headers.keys.forEach { assertNull(noScope.header(it)) }
    }

    @Test fun httpsDowngradeAndEmbeddedCredentialsFailBeforeTransport() {
        val client = MediaPrivateRequestContext.scopedClient(MediaPrivateRequestContext.Value(url, headers), publicOnly = false)
        for (target in listOf("http://cdn.example/segment.ts", "https://user:password@cdn.example/key"))
            rejected("UNSUPPORTED_URI") { intercepted(client, target, MediaPrivateRequestContext.Hop()) }
    }

    @Test fun productionTargetPolicyRejectsPrivateLiteralSubresourcesBeforeProceeding() {
        val client = MediaPrivateRequestContext.scopedClient(MediaPrivateRequestContext.Value(url, headers))
        for (host in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "[::1]", "[2001:db8::1]"))
            rejected("UNSUPPORTED_URI") { intercepted(client, "https://$host/key", MediaPrivateRequestContext.Hop()) }
    }

    private fun intercepted(client: OkHttpClient, url: String, hop: MediaPrivateRequestContext.Hop?): Request {
        val input = Request.Builder().url(url).tag(MediaPrivateRequestContext.Hop::class.java, hop)
            .header("Cookie", "injected-cookie").header("Origin", "https://injected.example")
            .header("Referer", "https://injected.example/secret").header("User-Agent", "injected-agent")
            .header("Authorization", "injected-auth").header("Proxy-Authorization", "injected-proxy")
            .header("Range", "bytes=1-4").build()
        var output: Request? = null
        val chain = java.lang.reflect.Proxy.newProxyInstance(Interceptor.Chain::class.java.classLoader,
            arrayOf(Interceptor.Chain::class.java)) { _, method, args ->
            when (method.name) {
                "request" -> input
                "proceed" -> {
                    val sent = args!![0] as Request
                    output = sent
                    Response.Builder().request(sent).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("".toResponseBody()).build()
                }
                else -> error("Unexpected Chain call: ${method.name}")
            }
        } as Interceptor.Chain
        client.networkInterceptors.single().intercept(chain).close()
        return requireNotNull(output)
    }

    @Test fun actualDataSourceRedirectsRetainHopScopeAcrossForeignOriginAndReturn() {
        FixtureServer().use { one -> FixtureServer().use { two ->
            one.redirects["/same"] = "${one.origin}/same-end"
            one.redirects["/cross"] = "${two.origin}/return"
            two.redirects["/return"] = "${one.origin}/returned"
            val base = OkHttpClient()
            try {
                val factory = MediaPrivateRequestContext.factory(MediaPrivateRequestContext.Value("${one.origin}/root",
                    mapOf("User-Agent" to "expected-agent")), base = base, publicOnly = false)
                fun load(target: String) {
                    val source = factory.createDataSource()
                    try {
                        source.open(DataSpec.Builder().setUri(Uri.parse(target)).setHttpRequestHeaders(mapOf(
                            "Cookie" to "injected", "Authorization" to "injected", "Referer" to "https://injected.example/"
                        )).build())
                        val bytes = ByteArray(4)
                        var total = 0
                        while (total < bytes.size) {
                            val count = source.read(bytes, total, bytes.size - total)
                            assertTrue(count > 0)
                            total += count
                        }
                        assertEquals("data", bytes.toString(Charsets.US_ASCII))
                    } finally { source.close() }
                }
                load("${one.origin}/same")
                load("${one.origin}/cross")
                load("${two.origin}/child")
                for (path in listOf("/same", "/same-end", "/cross"))
                    assertEquals("expected-agent", one.seen.getValue(path)["user-agent"])
                assertNull(one.seen.getValue("/returned")["user-agent"])
                assertNull(two.seen.getValue("/return")["user-agent"])
                assertNull(two.seen.getValue("/child")["user-agent"])
                for (request in one.seen.values + two.seen.values)
                    for (name in listOf("cookie", "authorization", "referer")) assertNull(name, request[name])
            } finally { base.dispatcher.executorService.shutdownNow(); base.connectionPool.evictAll() }
        } }
    }

    private class FixtureServer : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        val redirects = ConcurrentHashMap<String, String>()
        val seen = ConcurrentHashMap<String, Map<String, String>>()
        private val worker = Thread {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val first = input.readLine() ?: return@use
                        val path = first.substringAfter(' ').substringBefore(' ')
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = input.readLine() ?: break
                            if (line.isEmpty()) break
                            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                        }
                        seen[path] = headers
                        val redirect = redirects[path]
                        val response = if (redirect == null) "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\ndata"
                            else "HTTP/1.1 302 Found\r\nLocation: $redirect\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                        socket.getOutputStream().flush()
                    }
                } catch (_: IOException) { }
            }
        }.apply { isDaemon = true; start() }
        override fun close() { server.close(); worker.join(1000) }
    }
}
