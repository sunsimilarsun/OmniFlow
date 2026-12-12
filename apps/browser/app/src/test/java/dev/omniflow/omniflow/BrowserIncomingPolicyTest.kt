package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder

class BrowserIncomingPolicyTest {
    @Test fun savedDefaultEngineOnlyChangesAutomaticKeywordSearch() {
        val words = "函数 单调性"
        assertTrue(BrowserSearchPolicy.resolve(words, defaultEngineId = "baidu")!!.startsWith("https://www.baidu.com/s?wd="))
        assertTrue(BrowserSearchPolicy.resolve(words, defaultEngineId = "duckduckgo")!!.startsWith("https://duckduckgo.com/?q="))
        assertTrue(BrowserSearchPolicy.resolve(words)!!.startsWith("https://www.bing.com/search?q="))
        for (engine in listOf("bing", "baidu", "duckduckgo", "missing-engine")) {
            assertEquals("https://example.org/path?sig=a%2Bb", BrowserSearchPolicy.resolve(
                "https://example.org/path?sig=a%2Bb", defaultEngineId = engine))
            assertEquals("https://example.org/path", BrowserSearchPolicy.resolve("example.org/path", defaultEngineId = engine))
        }
    }

    @Test fun explicitEngineStillOverridesDefaultAndCanSearchAnAddress() {
        assertTrue(BrowserSearchPolicy.resolve("hello", "bing", "baidu")!!.startsWith("https://www.bing.com/search?q="))
        val urlSearch = BrowserSearchPolicy.resolve("https://example.org/?x=1", "duckduckgo", "baidu")!!
        assertTrue(urlSearch.startsWith("https://duckduckgo.com/?q=https%3A%2F%2Fexample.org"))
        assertNull(BrowserSearchPolicy.resolve("hello", defaultEngineId = "missing-engine"))
        assertNull(BrowserSearchPolicy.resolve("hello", "missing-engine", "bing"))
        assertNull(BrowserSearchPolicy.resolve("javascript:alert(1)", defaultEngineId = "baidu"))
        assertNull(BrowserSearchPolicy.resolve("https://user:password@example.org/", defaultEngineId = "baidu"))
    }

    @Test fun externalHttpAndDomainsOpenWithoutChangingSignedQuery() {
        val direct = "https://example.org/watch?signature=a%2Bb+C&x=1#position"
        assertEquals(BrowserIncomingPolicy.Result(url = direct), BrowserIncomingPolicy.parse(direct))
        assertEquals(BrowserIncomingPolicy.Result(url = direct), BrowserIncomingPolicy.parse("  $direct  "))
        assertEquals(BrowserIncomingPolicy.Result(url = "https://example.org/path?q=a%2Bb"),
            BrowserIncomingPolicy.parse("example.org/path?q=a%2Bb"))
        assertEquals("http://127.0.0.1:8765/", BrowserIncomingPolicy.parse("http://127.0.0.1:8765/").url)
        assertEquals("https://example.org:8443/path", BrowserIncomingPolicy.parse("example.org:8443/path").url)
    }

    @Test fun ordinarySharedTextOnlyPrefillsSearchWithoutNetworkNavigation() {
        for (text in listOf("函数 单调性", "hello", "请阅读 https://example.org/a 再讨论", "下周三会议安排")) {
            val result = BrowserIncomingPolicy.parse(text)
            assertNull(result.url)
            assertNull(result.error)
            assertEquals(text, result.searchText)
            val search = BrowserSearchPolicy.resolve(text, defaultEngineId = "baidu")!!
            assertTrue(search.startsWith("https://www.baidu.com/s?wd="))
            assertEquals(text, URLDecoder.decode(search.substringAfter("?wd="), "UTF-8"))
        }
    }

    @Test fun invalidExternalAddressKeepsEditableTextAndNeverBecomesHomeOrSearchUrl() {
        val inputs = listOf("javascript:alert(1)", "file:///private/file", "content://private/file",
            "intent://example.org", "data:text/html,hello", "about:blank", "ftp://example.org/a",
            "https://user:password@example.org/", "https://@example.org/", "https://example.org:99999/",
            "https://bad host/a", "http://", "https://example.org/%GG", "example.org:99999/path", "https://example.org/\u0000",
            "1https://example.org", "javascript: alert(1)", "ftp://example.org/a more")
        for (text in inputs) {
            val result = BrowserIncomingPolicy.parse(text)
            assertNull(text, result.url)
            assertNotNull(text, result.error)
            assertEquals(text.trim(), result.searchText)
            if (text == BrowserUrlPolicy.BLANK) {
                assertEquals(BrowserUrlPolicy.BLANK, BrowserSearchPolicy.resolve(text, defaultEngineId = "baidu"))
            } else assertNull(BrowserSearchPolicy.resolve(text, defaultEngineId = "baidu"))
        }
    }

    @Test fun absentAndOversizedInputDoNotTurnIntoBlankOrTruncatedAddresses() {
        for (text in listOf(null, "", "   ")) {
            val result = BrowserIncomingPolicy.parse(text)
            assertNull(result.url)
            assertNull(result.searchText)
            assertNotNull(result.error)
        }
        val prefix = "https://example.org/?signature="
        val longest = prefix + "a".repeat(BrowserUrlPolicy.MAX_URL_LENGTH - prefix.length)
        assertEquals(longest, BrowserIncomingPolicy.parse(longest).url)
        val tooLong = BrowserIncomingPolicy.parse(longest + "b")
        assertNull(tooLong.url)
        assertNull(tooLong.searchText)
        assertNotNull(tooLong.error)
        // Adding an implicit HTTPS prefix must not exceed the restored URL budget.
        val longDomain = "example.org/" + "a".repeat(BrowserUrlPolicy.MAX_URL_LENGTH - "example.org/".length)
        val expanded = BrowserIncomingPolicy.parse(longDomain)
        assertNull(expanded.url)
        assertNotNull(expanded.error)
        assertEquals(longDomain, expanded.searchText)
    }
}
