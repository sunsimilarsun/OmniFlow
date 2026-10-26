package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaHlsHeaderIndexTest {
    private fun scope(url: String) = MediaHlsScope.scopeForManifest(url)!!

    @Test fun longestMatchingDirectoryOverridesParentWithoutCrossOriginLeakage() {
        val parent = scope("https://cdn.example.org/a/master.m3u8")
        val nested = scope("https://cdn.example.org/a/720p/child.m3u8")
        val index = MediaHlsHeaderIndex(listOf(
            MediaHlsHeaderIndex.Entry(parent, mapOf("Referer" to "https://site.example/")),
            MediaHlsHeaderIndex.Entry(nested, mapOf("User-Agent" to "OmniFlow Test"))
        ))
        assertEquals(mapOf("Referer" to "https://site.example/"),
            index.headersFor("https://cdn.example.org/a/video.ts?sig=secret"))
        assertEquals(mapOf("User-Agent" to "OmniFlow Test"),
            index.headersFor("https://cdn.example.org/a/720p/seg.ts"))
        assertEquals(emptyMap<String, String>(),
            index.headersFor("https://cdn.example.org/b/seg.ts"))
        assertEquals(emptyMap<String, String>(),
            index.headersFor("https://different.example.org/a/720p/seg.ts"))
        assertEquals(emptyMap<String, String>(),
            index.headersFor("http://cdn.example.org/a/720p/seg.ts"))
    }

    @Test fun ambiguousLongestHeadersFailClosedButIdenticalOnesAreSafe() {
        val same = scope("https://cdn.example.org/s1/master.m3u8")
        val a = MediaHlsHeaderIndex.Entry(same, mapOf("Referer" to "https://a.example/"))
        val b = MediaHlsHeaderIndex.Entry(same, mapOf("Referer" to "https://b.example/"))
        val url = "https://cdn.example.org/s1/chunk.m4s"
        assertEquals(emptyMap<String, String>(),
            MediaHlsHeaderIndex(listOf(a, b)).headersFor(url))
        assertEquals(a.headers,
            MediaHlsHeaderIndex(listOf(a, a)).headersFor(url))
    }

    @Test fun invalidScopeAndUnsafeChildNeverInheritHeaders() {
        val safe = scope("https://cdn.example.org/video/main.m3u8")
        val forged = MediaHlsScope.Scope(safe.origin, "/")
        val index = MediaHlsHeaderIndex(listOf(
            MediaHlsHeaderIndex.Entry(forged, mapOf("Referer" to "https://bad.example/")),
            MediaHlsHeaderIndex.Entry(safe, mapOf(
                "Referer" to "https://site.example/",
                "Cookie" to "secret",
                "Authorization" to "Bearer secret"
            ))
        ))
        assertEquals(mapOf("Referer" to "https://site.example/"),
            index.headersFor("https://cdn.example.org/video/part.ts"))
        for (unsafe in listOf(
            "https://cdn.example.org/video/../secret.ts",
            "https://cdn.example.org/video/.",
            "https://cdn.example.org/video/%2e%2e/secret.ts",
            "https://cdn.example.org/video/%2fsecret.ts",
            "https://user:pass@cdn.example.org/video/part.ts"
        )) {
            assertTrue("Unsafe path: $unsafe", index.headersFor(unsafe).isEmpty())
        }
    }

    @Test fun parentDoesNotOverrideEmptyMoreSpecificHeaders() {
        val parent = scope("https://cdn.example.org/a/master.m3u8")
        val child = scope("https://cdn.example.org/a/child/master.m3u8")
        val index = MediaHlsHeaderIndex(listOf(
            MediaHlsHeaderIndex.Entry(parent, mapOf("User-Agent" to "Example")),
            MediaHlsHeaderIndex.Entry(child, emptyMap())
        ))
        assertTrue(index.headersFor("https://cdn.example.org/a/child/segment.ts").isEmpty())
    }
}
