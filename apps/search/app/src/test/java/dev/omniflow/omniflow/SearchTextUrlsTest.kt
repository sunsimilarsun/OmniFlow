package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchTextUrlsTest {
    @Test fun findsWebLinksWithinProseInTheirOriginalOrder() {
        assertEquals(listOf("https://Example.org/A?q=a%2Fb+c&x=1#Part", "https://www.example.net/info", "https://docs.example.com/help"),
            SearchTextUrls.extract("看看：https://Example.org/A?q=a%2Fb+c&x=1#Part，然后 www.example.net/info 或 docs.example.com/help。"))
        assertEquals(listOf("https://example.org"), SearchTextUrls.extract("https://example.org 后面还有说明"))
    }

    @Test fun trimsSentenceWrappersButKeepsBalancedPathParentheses() {
        assertEquals(listOf("https://example.org/a(b)", "https://example.net/x", "https://example.com/a(b(c))"),
            SearchTextUrls.extract("（https://example.org/a(b)）。[文档](https://example.net/x). 'https://example.com/a(b(c))'"))
        assertEquals(listOf("https://example.org/中文?q=你好&mark=%E3%80%82"),
            SearchTextUrls.extract("《https://example.org/中文?q=你好&mark=%E3%80%82》"))
    }

    @Test fun suppliesOnlyMissingSchemeAndDoesNotDecodeOrReencode() {
        val exact = "HTTP://EXAMPLE.org:8080/A%2fb?q=a+b&x=%252F&x=two#KeepCase"
        assertEquals(listOf(exact), SearchTextUrls.extract("链接 <$exact>"))
        assertEquals(listOf("https://example.org/a?x=1,2;y=3!4", "https://example.net/a'b"),
            SearchTextUrls.extract("example.org/a?x=1,2;y=3!4 example.net/a'b"))
        for (tail in listOf("!", ";", "'", "*", "?", "=")) {
            val value = "https://example.org/path?q=value$tail"
            assertEquals(value, listOf(value), SearchTextUrls.extract(value))
        }
    }

    @Test fun foldsOnlySchemeAndHostForDeduplicationAndKeepsTheFirstSpelling() {
        assertEquals(listOf("https://EXAMPLE.org/A?q=X", "http://example.org/A?q=X", "https://example.org/a?q=X", "https://example.org/A?q=x"),
            SearchTextUrls.extract("https://EXAMPLE.org/A?q=X HTTPS://example.ORG/A?q=X example.org/A?q=X http://example.org/A?q=X https://example.org/a?q=X https://example.org/A?q=x"))
    }

    @Test fun emailsDecimalsInvalidHostsAndOtherProtocolsAreNotWebSuggestions() {
        for (text in listOf("person@example.org", "person+tag@sub.example.org", "3.14 1.2.3 v2.1", "-bad.example.org _bad.example.org",
            "javascript:window.open('https://example.org')", "javascript:window.open(\"https://example.org\")",
            "file:///tmp/example.org", "intent://example.org/#Intent;end",
            "mailto:user@example.org", "ftp://example.org/a", "data:text/plain,https://example.org", "https://user@example.org/a",
            "https://example.org:99999/a", "https://example.org:abc/a", "https://bad_host.org/a", "https://999.2.3.4/a")) {
            assertTrue(text, SearchTextUrls.extract(text).isEmpty())
        }
    }

    @Test fun explicitLocalAddressesAndInternationalHostsRemainLiteral() {
        assertEquals(listOf("http://localhost:8080/a", "http://192.168.1.2:80/a", "https://[::1]:8443/path", "https://例子.测试/路径"),
            SearchTextUrls.extract("http://localhost:8080/a http://192.168.1.2:80/a https://[::1]:8443/path https://例子.测试/路径"))
        assertTrue(SearchTextUrls.extract("192.168.1.2 localhost").isEmpty())
    }

    @Test fun wholeAddressPreservesLongUrlsAndLegalTerminalPunctuation() {
        val long = "https://example.org/?q=" + "a".repeat(4000)
        assertEquals(long, SearchTextUrls.wholeWebAddress("  $long  "))
        assertEquals(listOf(long), SearchTextUrls.extract(long))
        for (value in listOf("https://example.org/?q=1.2.", "https://example.org/?q=one,two,",
            "https://example.org/?q=)", "https://example.org./path", "https://例子.测试/中文?q=你好")) {
            assertEquals(value, value, SearchTextUrls.wholeWebAddress(value))
            assertEquals(value, listOf(value), SearchTextUrls.extract(value))
        }
        assertEquals("https://www.example.org/a", SearchTextUrls.wholeWebAddress("www.example.org/a"))
        assertEquals(listOf("https://example.org/path"), SearchTextUrls.extract("https://example.org/path，然后阅读说明。"))
    }

    @Test fun wholeAddressDoesNotStealPackageNamesCommandsOrParagraphs() {
        for (value in listOf("org.example.standardsearch", "example.org", "g https://example.org",
            "https://example.org 后面还有说明", "https://example.org\nhttps://example.net", "https://example.org/\u0000",
            "javascript:window.open('https://example.org')", "intent://example.org", "file:///tmp/example.org")) {
            assertNull(value, SearchTextUrls.wholeWebAddress(value))
        }
        assertEquals(listOf("https://org.example.standardsearch"), SearchTextUrls.extract("org.example.standardsearch"))
        assertNull(SearchTextUrls.wholeWebAddress("https://example.org/" + "a".repeat(8192)))
    }

    @Test fun boundedInputAndResultLimitsNeverTruncateALinkIntoAnotherTarget() {
        val text = (1..8).joinToString(" ") { "https://example.org/$it" }
        assertEquals((1..4).map { "https://example.org/$it" }, SearchTextUrls.extract(text, 100))
        assertEquals(listOf("https://example.org/1"), SearchTextUrls.extract(text, 1))
        assertTrue(SearchTextUrls.extract(text, 0).isEmpty())
        assertTrue(SearchTextUrls.extract("x".repeat(8193)).isEmpty())
        assertTrue(SearchTextUrls.extract("https://example.org/a\u0000").isEmpty())
        assertEquals(listOf("https://example.net/valid"),
            SearchTextUrls.extract("https://example.org/" + "a".repeat(2048) + " https://example.net/valid"))
    }
}
