package dev.omniflow.media

import dev.omniflow.omniflow.MediaPlaybackAddressPolicy
import dev.omniflow.omniflow.MediaPrivateRequestContext
import okhttp3.Dns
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
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, instrumentedPackages = ["dev.omniflow.omniflow"])
class MediaPlaybackDnsCompatibilityTest {
    @Test fun directPlaybackAndPersistentCacheUseTheSameSyntheticDnsAcceptance() {
        val answer = InetAddress.getByName("198.18.8.9")
        val requested = mutableListOf<String>()
        val underlying = object : Dns {
            override fun lookup(hostname: String) = listOf(answer).also { requested += hostname }
        }
        val direct = MediaTrialHttp.playbackDns(underlying::lookup)
        val persistent = MediaPrivateRequestContext.playbackDns(underlying)
        for (resolver in listOf(direct, persistent)) {
            assertEquals(listOf(answer), resolver.lookup("video.example.test"))
            try { resolver.lookup("198.18.8.9"); fail("Literal must not gain virtual-domain routing") }
            catch (error: MediaPlaybackAddressPolicy.DnsFailure) {
                assertEquals(MediaPlaybackAddressPolicy.DnsReason.REJECTED, error.reason)
            }
        }
        assertEquals(listOf("video.example.test", "198.18.8.9", "video.example.test", "198.18.8.9"), requested)
    }

    @Test fun bothResolversDistinguishLookupFailureFromAddressRejection() {
        for (failure in listOf(false, true)) {
            val underlying = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (failure) throw UnknownHostException("do-not-display.example.test")
                    return listOf(InetAddress.getByName("192.168.1.1"))
                }
            }
            for (resolver in listOf(MediaTrialHttp.playbackDns(underlying::lookup),
                MediaPrivateRequestContext.playbackDns(underlying))) {
                try { resolver.lookup("video.example.test"); fail() }
                catch (error: MediaPlaybackAddressPolicy.DnsFailure) {
                    assertEquals(if (failure) MediaPlaybackAddressPolicy.DnsReason.FAILED else
                        MediaPlaybackAddressPolicy.DnsReason.REJECTED, error.reason)
                    assertFalse(error.toString().contains("example.test"))
                }
            }
        }
    }

    @Test fun aDomainRequestCanReceiveSyntheticMediaButRedirectCannotUseVirtualIpLiteral() {
        val origin = "https://video.example.test/"
        MediaTrialHttp(origin, mapOf("Referer" to "https://page.example.test/watch")).use { direct ->
            val persistent = MediaPrivateRequestContext.scopedClient(MediaPrivateRequestContext.Value(
                origin + "master.m3u8", mapOf("Referer" to "https://page.example.test/watch")), OkHttpClient())
            for (client in listOf(direct.client, persistent)) {
                var calls = 0
                var redirect = false
                val request = Request.Builder().url(origin + "master.m3u8").build()
                val chain = java.lang.reflect.Proxy.newProxyInstance(Interceptor.Chain::class.java.classLoader,
                    arrayOf(Interceptor.Chain::class.java)) { _, method, args ->
                    when (method.name) {
                        "request" -> request
                        "proceed" -> {
                            calls++
                            Response.Builder().request(args!![0] as Request).protocol(Protocol.HTTP_1_1)
                                .code(if (redirect) 302 else 200).message("synthetic")
                                .apply { if (redirect) header("Location", "https://198.18.8.9/private") }
                                .body("#EXTM3U\n#EXT-X-ENDLIST\n".toResponseBody()).build()
                        }
                        else -> error("Unexpected chain call")
                    }
                } as Interceptor.Chain
                client.networkInterceptors.single().intercept(chain).use {
                    assertEquals(200, it.code)
                    assertTrue(it.body!!.string().startsWith("#EXTM3U"))
                }
                redirect = true
                try { client.networkInterceptors.single().intercept(chain).close(); fail() }
                catch (_: IOException) { assertEquals(2, calls) }
            }
        }
    }
}
