package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaResourceIdentityTest {
    @Test fun exactSignedQueryAndRequestContextRemainDistinct() {
        val url = "https://media.example/movie.mp4?account=a&token=secret"
        val first = MediaResourceIdentity.id(url)
        assertEquals(64, first.length)
        assertFalse(first.contains("secret"))
        assertEquals(first, MediaResourceIdentity.id(url))
        assertNotEquals(first, MediaResourceIdentity.id(url.replace("account=a", "account=b")))
        assertNotEquals(first, MediaResourceIdentity.id(url, mapOf("Referer" to "https://account.example/")))
        assertNotEquals(first, MediaResourceIdentity.id(url, mapOf("User-Agent" to "other-device")))
    }

    @Test fun sameResourceChildKeysShareOwnerButNeverCrossAccountScope() {
        val url = "https://media.example/master.m3u8?version=1"
        val id = MediaResourceIdentity.id(url)
        val child = "https://media.example/video/init.mp4"
        val key = MediaResourceIdentity.key(id, child)
        assertEquals(id, MediaResourceIdentity.owner(key))
        assertNotEquals(key, MediaResourceIdentity.key(MediaResourceIdentity.id(url + "&account=b"), child))
        assertNotEquals(key, MediaResourceIdentity.key(id, child + "?v=2"))
    }

    @Test fun rejectedHeadersDoNotBecomeAnImplicitAuthorizationScope() {
        val url = "https://media.example/video.mp4"
        // Protocol rejects these inputs. Identity independently refuses to accept them as safe context.
        assertEquals(MediaResourceIdentity.id(url), MediaResourceIdentity.id(url, mapOf("Authorization" to "secret")))
        assertEquals(MediaResourceIdentity.id(url), MediaResourceIdentity.id(url, mapOf("Cookie" to "account=private")))
    }

    @Test fun ipv6OriginSanitizingIsIdempotent() {
        val url = "https://[::1]/media/movie.mp4"
        val headers = mapOf("Referer" to "https://[::1]/page?private=1")
        val safe = MediaSourcePolicy.safeHeaders(url, headers)
        assertEquals("https://[::1]/", safe["Referer"])
        assertEquals(safe, MediaSourcePolicy.safeHeaders(url, safe))
        assertEquals(MediaResourceIdentity.id(url, headers), MediaResourceIdentity.id(url, safe))
    }

    @Test fun safeHeaderOriginScopeSurvivesRelativePathsAndCanonicalHost() {
        assertTrue(MediaSourcePolicy.sameOrigin("https://EXAMPLE.org:443/master.m3u8", "https://example.org/audio/segment.m4s"))
        assertTrue(MediaSourcePolicy.sameOrigin("http://example.org/master.m3u8", "http://example.org/video/segment.ts"))
        assertFalse(MediaSourcePolicy.sameOrigin("https://example.org/master.m3u8", "http://example.org/video/segment.ts"))
        assertFalse(MediaSourcePolicy.sameOrigin("https://example.org/master.m3u8", "https://other.example.org/video/segment.ts"))
        assertFalse(MediaSourcePolicy.sameOrigin("https://example.org:443/master.m3u8", "https://example.org:444/video/segment.ts"))
    }

    @Test fun localUriIdentityDoesNotRequireNetworkParsing() {
        assertEquals(64, MediaResourceIdentity.id("content://documents/tree/42/document/17").length)
    }
}
