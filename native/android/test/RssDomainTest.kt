package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class RssDomainTest {
    private val subscription = RssSubscription("feed_1", "News",
        "https://example.com/rss.xml", folder = "Tech")

    @Test fun rssAndAtomDecodeWithStableSourceScopedArticleIdentity() {
        val rss = """<?xml version="1.0"?>
            <rss version="2.0"><channel><item>
              <title>Alpha</title><link>https://example.com/a</link>
              <description><![CDATA[<b>Hello</b> <script>danger()</script>world]]></description>
            </item></channel></rss>"""
        val first = RssDomain.decodeFeed(subscription, rss).single()
        val again = RssDomain.decodeFeed(subscription, rss).single()
        assertEquals(first.id, again.id)
        assertEquals(32, first.id.length)
        assertEquals("Hello world", first.body)
        assertEquals("https://example.com/a", first.url)
        assertNotEquals(first.id, RssDomain.decodeFeed(
            subscription.copy(id = "feed_2"), rss).single().id)
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom">
            <entry><title>News</title><link href="/news" rel="alternate"/>
            <summary>Details</summary><updated>2026-10-28</updated></entry>
        </feed>"""
        val atomItem = RssDomain.decodeFeed(subscription, atom).single()
        assertEquals("https://example.com/news", atomItem.url)
        assertEquals("Details", atomItem.body)
    }

    @Test fun badXmlAndDtdNeverProduceArticles() {
        for (raw in listOf(
            "<rss><channel><item>",
            "<!DOCTYPE foo [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><rss/>",
            "<!ENTITY dangerous><rss/>",
            "<other><item><title>X</title></item></other>"
        )) {
            try { RssDomain.decodeFeed(subscription, raw); fail("Should reject feed") }
            catch (_: RssDomainFailure) { }
        }
        assertTrue(RssDomain.decodeFeed(subscription, "<rss><channel/></rss>").isEmpty())
    }

    @Test fun keywordIncludesAndExcludesAreAppliedWithoutScripts() {
        val rss = """<rss><channel>
           <item><title>Kotlin new release</title><description>mobile</description></item>
           <item><title>Kotlin old version</title><description>legacy</description></item>
           <item><title>Dart article</title></item>
        </channel></rss>"""
        val matches = RssDomain.decodeFeed(subscription.copy(
            include = "kotlin", exclude = "legacy"), rss)
        assertEquals(1, matches.size)
        assertTrue(matches.single().title.contains("new"))
    }

    @Test fun opmlImportsFoldersSuppressesDuplicatesAndRoundTrips() {
        val opml = """<?xml version="1.0"?>
          <opml version="2.0"><body><outline text="Tech">
            <outline text="Feed1" xmlUrl="https://example.com/rss.xml"/>
            <outline text="Feed1 duplicate" xmlUrl="https://example.com/rss.xml"/>
          </outline><outline title="Other">
            <outline title="Feed2" xmlUrl="https://another.example/feed"/>
          </outline></body></opml>"""
        val feeds = RssDomain.decodeOpml(opml)
        assertEquals(2, feeds.size)
        assertEquals(setOf("Tech", "Other"), feeds.map { it.folder }.toSet())
        val restored = RssDomain.decodeOpml(RssDomain.encodeOpml(feeds))
        assertEquals(feeds.map { it.endpoint }, restored.map { it.endpoint })
        assertEquals(feeds.map { it.folder }, restored.map { it.folder })
        assertTrue(RssDomain.encodeOpml(feeds).startsWith("<?xml "))
    }

    @Test fun unsafeOpmlAndUrlsAreRejected() {
        val urls = listOf("http://example.com/feed", "https://user:pass@example.com/rss",
            "https://localhost/feed", "https://example.com:8443/rss",
            "file:///etc/passwd", "https://example.com/feed#x")
        for (url in urls) {
            try { RssDomain.publicHttps(url); fail("Accepted unsafe URL") }
            catch (_: RssDomainFailure) { }
        }
        try { RssDomain.decodeOpml("<!DOCTYPE opml><opml><body/></opml>")
            fail("DTD OPML accepted")
        } catch (_: RssDomainFailure) { }
    }

    @Test fun dnsResolutionPolicyRejectsNonRoutableIps() {
        for (address in listOf("127.0.0.1", "10.10.10.10", "192.168.1.5",
            "169.254.169.254", "100.64.1.1", "198.51.100.2", "0.0.0.0",
            "::1", "fc00::1", "2001:db8::2", "2002::1")) {
            assertFalse(address, RssNetwork.checkAddress(InetAddress.getByName(address)))
        }
        assertTrue(RssNetwork.checkAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun charsetDeclarationBomAndMalformedUtf8AreHandled() {
        val xml = """<?xml version="1.0" encoding="GBK"?>
            <rss><channel><item><title>中文订阅</title></item></channel></rss>"""
        val bytes = xml.toByteArray(java.nio.charset.Charset.forName("GB18030"))
        val decoded = RssNetwork.decodeResponse(bytes, "application/rss+xml", "rss")
        assertEquals("中文订阅", RssDomain.decodeFeed(subscription, decoded).single().title)
        val bom = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            "<rss><channel/></rss>".toByteArray(Charsets.UTF_8)
        assertTrue(RssNetwork.decodeResponse(bom,
            "application/rss+xml; charset=UTF-8", "rss").startsWith("<rss>"))
        try {
            RssNetwork.decodeResponse(byteArrayOf(0xc3.toByte(), 0x28),
                "application/rss+xml", "rss")
            fail("Malformed UTF-8 accepted")
        } catch (error: RssNetworkFailure) {
            assertEquals("ENCODING_INVALID", error.code)
        }
    }

    @Test fun duplicateUrlNormalizationAndSafeOpmlExport() {
        assertEquals(RssDomain.publicHttps("https://EXAMPLE.com:443/a?q=one"),
            RssDomain.publicHttps("https://example.com/a?q=one"))
        val feed = subscription.copy(endpoint = "https://example.com/rss.xml?token=abc")
        val xml = RssDomain.encodeOpml(listOf(feed, subscription.copy(id = "normal")))
        assertFalse(xml.contains("token=abc"))
        assertEquals(1, RssDomain.decodeOpml(xml).size)
    }

    @Test fun sourceLimitsRejectUnauthorizedRefreshIntervalsAndFilters() {
        for (minute in listOf(-1, 1, 2, 999)) {
            try { RssDomain.source(subscription.copy(refreshMinutes = minute))
                fail("Accepted interval") } catch (_: RssDomainFailure) { }
        }
        assertEquals("Tech", RssDomain.source(subscription).folder)
    }
}
