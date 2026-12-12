package dev.omniflow.media

import android.net.Uri
import androidx.media3.datasource.DataSpec
import java.net.ServerSocket
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaTrialHttpTest {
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
                        val path = input.readLine().substringAfter(' ').substringBefore(' ')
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
    @Test fun actualMedia3DataSourceKeepsSameOriginContextAndStripsAcrossRedirectAndReturn() {
        val one = FixtureServer()
        val two = FixtureServer()
        val first = one.origin
        val second = two.origin
        one.redirects["/same"] = "$first/ok"
        one.redirects["/cross"] = "$second/back"
        two.redirects["/back"] = "$first/returned"
        try {
            MediaTrialHttp("$first/", mapOf("User-Agent" to "trial-agent"), OkHttpClient(), publicTargetsOnly = false).use { http ->
                fun load(url: String) {
                    val source = http.factory().createDataSource()
                    try { source.open(DataSpec(Uri.parse(url))); assertEquals(4, source.read(ByteArray(10), 0, 10)) }
                    finally { source.close() }
                }
                load("$first/same")
                load("$first/cross")
                load("$second/subresource")
                fun ua(key: String): String? { val fixture = if (key.startsWith("one")) one else two; return fixture.seen[key.drop(3)]!!["user-agent"] }
                assertEquals("trial-agent", ua("one/same"))
                assertEquals("trial-agent", ua("one/ok"))
                assertEquals("trial-agent", ua("one/cross"))
                assertNull(ua("two/back"))
                assertNull(ua("one/returned"))
                assertNull(ua("two/subresource"))
            }
        } finally { one.close(); two.close() }
    }

    @Test fun actualNetworkInterceptorNeverRestoresSecretsAfterForeignOriginOrScheme() {
        val headers = mapOf("User-Agent" to "trial", "Cookie" to "sid=synthetic", "Origin" to "https://page.example",
            "Referer" to "https://page.example/watch?id=private")
        MediaTrialHttp("https://cdn.example/", headers).use { http ->
            val scope = MediaTrialHttp.HopScope()
            fun hop(url: String): Request {
                val input = Request.Builder().url(url).tag(MediaTrialHttp.HopScope::class.java, scope)
                    .header("Cookie", "injected").header("Authorization", "never-forward").build()
                var output: Request? = null
                val chain = java.lang.reflect.Proxy.newProxyInstance(Interceptor.Chain::class.java.classLoader,
                    arrayOf(Interceptor.Chain::class.java)) { _, method, args ->
                    when (method.name) {
                        "request" -> input
                        "proceed" -> {
                            output = args!![0] as Request
                            Response.Builder().request(output).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                                .body("".toResponseBody()).build()
                        }
                        else -> error("Unexpected Chain call: ${method.name}")
                    }
                } as Interceptor.Chain
                http.client.networkInterceptors.single().intercept(chain).close()
                return output!!
            }
            val same = hop("https://cdn.example/segment.ts")
            for ((name, value) in headers) assertEquals(value, same.header(name))
            assertNull(same.header("Authorization"))
            for (url in listOf("https://cdn.example:444/a", "https://cdn.example/returned")) {
                val stripped = hop(url)
                for (name in headers.keys + "Authorization") assertNull(stripped.header(name))
            }
        }
    }
    @Test fun productionClientRejectsLoopbackAndNonPublicDnsBeforeOpeningSocket() {
        MediaTrialHttp("http://127.0.0.1/", emptyMap()).use { http ->
            try { http.client.newCall(Request.Builder().url("http://127.0.0.1:9/x").build()).execute().close(); fail() }
            catch (error: IOException) { assertTrue(error.toString().contains("Public target required")) }
        }
        for (ip in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "::1", "2001:db8::1"))
            assertFalse(ip, MediaTrialHttp.publicAddress(InetAddress.getByName(ip)))
        assertTrue(MediaTrialHttp.publicAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun httpsRootRefusesDowngradedSubresourceBeforeAnyConnection() {
        MediaTrialHttp("https://cdn.example/", emptyMap()).use { http ->
            try { http.client.newCall(Request.Builder().url("http://8.8.8.8/segment.ts").build()).execute().close(); fail() }
            catch (error: IOException) { assertEquals("HTTPS playback cannot downgrade", error.message) }
        }
    }
    @Test fun manifestUserinfoAndRedirectToPrivateLiteralAreRejectedBeforeNextConnection() {
        MediaTrialHttp("https://cdn.example/", emptyMap()).use { http ->
            try { http.client.newCall(Request.Builder().url("https://name:password@cdn.example/segment.ts").build()).execute().close(); fail() }
            catch (error: IOException) { assertEquals("URL credentials are not supported", error.message) }
        }
        FixtureServer().use { server ->
            val fixtureOrigin = server.origin.replace("127.0.0.1", "fixture.example")
            val base = OkHttpClient.Builder().dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
            }).build()
            server.redirects["/redirect"] = "http://127.0.0.1:9/private"
            MediaTrialHttp("$fixtureOrigin/", emptyMap(), base).use { http ->
                try { http.client.newCall(Request.Builder().url("$fixtureOrigin/redirect").build()).execute().close(); fail() }
                catch (error: IOException) { assertEquals("Public target required", error.message) }
                assertEquals(setOf("/redirect"), server.seen.keys)
                server.redirects["/redirect"] = fixtureOrigin.replace("http://", "http://name:password@") + "/private"
                try { http.client.newCall(Request.Builder().url("$fixtureOrigin/redirect").build()).execute().close(); fail() }
                catch (error: IOException) { assertEquals("URL credentials are not supported", error.message) }
                assertEquals(setOf("/redirect"), server.seen.keys)
            }
        }
    }
}
