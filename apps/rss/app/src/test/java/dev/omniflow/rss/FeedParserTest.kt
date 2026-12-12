package dev.omniflow.rss

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class FeedParserTest {
    private fun parse(xml: String, source: Source = Source.COAST) =
        xml.byteInputStream().use { FeedParser.parse(source, it) }

    private fun fixture(name: String) = File("src/main/assets", name).inputStream()
    private val library = Library(::fixture)
    private fun reject(reason: FeedException.Problem, xml: String) {
        val failure = assertThrows(FeedException::class.java) { parse(xml) }
        assertEquals(reason, failure.problem)
    }

    private fun rss(body: String) =
        """<rss version="2.0"><channel><title>刊物 &amp; 海</title>$body</channel></rss>"""
    private val item = "<item><guid>one</guid><title>标题一</title></item>"

    @Test fun bundledSourcesProduceSixRealItemsAndChronologicalOrder() {
        val snapshot = library.load()
        assertTrue(snapshot.problems.isEmpty())
        assertEquals(listOf("海岸来信", "城市切片"), snapshot.subscriptions.values.map { it.title })
        assertEquals(listOf("RSS 2.0", "Atom 1.0"), snapshot.subscriptions.values.map { it.format })
        assertEquals(6, snapshot.items.size)
        assertEquals(6, snapshot.items.map { it.key }.toSet().size)
        assertTrue(snapshot.items.all { it.publishedAt != null })
        assertEquals("沿着海岸，等灯塔亮起", snapshot.items.first().title)
        assertTrue(snapshot.items.first().body.contains("修船铺"))
        val atom = snapshot.items[1]
        assertEquals("https://city.example.invalid/shop", atom.address)
        assertEquals(69 * 60_000L, snapshot.items.first().publishedAt!! - atom.publishedAt!!)
        assertTrue(snapshot.items.single { it.title == "屋檐下的公共客厅" }.body.isEmpty())
    }

    @Test fun parsesNewInputsAndXmlEntitiesWithoutDependingOnFixtureStrings() {
        val a = parse(rss(item.replace("标题一", "  白昼  &amp;  黑夜  "))).items.single()
        val b = parse(rss(item.replace("标题一", "另一篇题名"))).items.single()
        assertEquals("刊物 & 海", a.publication)
        assertEquals("白昼 & 黑夜", a.title)
        assertEquals("另一篇题名", b.title)
        assertEquals(a.key, b.key)
        assertNull(a.publishedAt)
        assertNull(a.address)
    }

    @Test fun namespacesCdataAndLinkFallbackAreHandled() {
        val xml = """<a:feed xmlns:a="http://www.w3.org/2005/Atom" xmlns:m="urn:other">
            <m:title>无关</m:title><a:title>新刊</a:title><a:entry>
            <a:title>新的内容</a:title><a:link href="https://books.example.invalid/p"/>
            <a:content type="text"><![CDATA[纸上的 <b>原样文字</b>]]></a:content>
            </a:entry></a:feed>"""
        val article = parse(xml, Source.CITY).items.single()
        assertEquals("新刊", article.publication)
        assertEquals("纸上的 <b>原样文字</b>", article.body)
        assertEquals("city:https://books.example.invalid/p", article.key)
    }

    @Test fun damagedXmlCannotPartiallyReplaceAnEarlierSourceAndRecoveryWorks() {
        val before = library.load()
        val bad = library.load(before, damaged = true)
        assertEquals(mapOf(Source.COAST to FeedException.Problem.MALFORMED), bad.problems)
        assertSame(before.subscriptions[Source.COAST], bad.subscriptions[Source.COAST])
        assertEquals(before.items, bad.items)
        assertFalse(bad.items.any { it.key.contains("should-never") })
        assertEquals(before, library.load(bad))
    }

    @Test fun missingSourceDoesNotHideTheOtherFeed() {
        val broken = Library { if (it == Source.CITY.asset) throw IOException() else fixture(it) }.load()
        assertEquals(mapOf(Source.CITY to FeedException.Problem.UNAVAILABLE), broken.problems)
        assertEquals(3, broken.items.size)
        assertTrue(broken.items.all { it.source == Source.COAST })
        assertEquals(6, library.load(broken).items.size)
    }

    @Test fun rejectsDtdInternalAndExternalEntitiesBeforeParsing() {
        for (decl in listOf(
            """<!DOCTYPE rss>""",
            """<!DOCTYPE rss SYSTEM "urn:fixture:unused">""",
            """<!DOCTYPE rss [<!ENTITY label "sample">]>""",
            """<!DOCTYPE rss [<!ENTITY label SYSTEM "urn:fixture:unused">]>""",
            """<!ENTITY label "sample">""",
        )) reject(FeedException.Problem.BLOCKED, decl + rss(item))
    }

    @Test fun rejectsProcessingInstructionsIncludesAndExternalContent() {
        reject(FeedException.Problem.BLOCKED, """<?xml-stylesheet href="urn:test"?>""" + rss(item))
        reject(FeedException.Problem.BLOCKED, rss("""<i:include xmlns:i="http://www.w3.org/2001/XInclude" href="urn:test"/>"""))
        reject(FeedException.Problem.BLOCKED, """<feed xmlns="http://www.w3.org/2005/Atom"><content src="urn:test"/></feed>""")
    }

    @Test fun displayOnlyAddressesCannotBeArbitrarySchemesOrRealDestinations() {
        for (url in listOf("urn:example:unsupported", "https://example.org/", "http://a.example.invalid/p",
            "https://a.example.invalid:23/p", "https://a@b.example.invalid/p", "bad address")) {
            val article = parse(rss(item.replace("</item>", "<link>$url</link></item>"))).items.single()
            assertNull(article.address)
        }
    }

    @Test fun boundsBytesNodesItemsDepthAndFieldLength() {
        reject(FeedException.Problem.LIMIT, rss("x".repeat(96 * 1024)))
        reject(FeedException.Problem.LIMIT, rss("<a/>".repeat(1_024)))
        reject(FeedException.Problem.LIMIT, rss(item.repeat(65)))
        reject(FeedException.Problem.LIMIT, rss("<n>".repeat(19) + "</n>".repeat(19)))
        reject(FeedException.Problem.LIMIT, rss("<note>" + "a".repeat(16_385) + "</note>"))
    }

    @Test fun rejectsMalformedUnsupportedAndIncompleteSources() {
        reject(FeedException.Problem.UNSUPPORTED, "<feed/>")
        reject(FeedException.Problem.UNSUPPORTED, "<rss version=\"1.0\"/>")
        reject(FeedException.Problem.INCOMPLETE, rss(item + item))
        reject(FeedException.Problem.INCOMPLETE, rss("<item><title>没有 ID 或链接</title></item>"))
        reject(FeedException.Problem.INCOMPLETE, rss("<item><guid>x</guid></item>"))
        reject(FeedException.Problem.MALFORMED, rss(item).dropLast(3))
        val failure = assertThrows(FeedException::class.java) {
            FeedParser.parse(Source.CITY, ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28)))
        }
        assertEquals(FeedException.Problem.MALFORMED, failure.problem)
    }

    @Test fun sourceAndKeywordAndStatusFiltersDoNotMutateArticles() {
        val snapshot = library.load()
        assertEquals(1, snapshot.select(null, "海岸   灯塔").size)
        assertEquals(0, snapshot.select(Source.CITY, "灯塔").size)
        assertEquals(3, snapshot.select(Source.COAST, "").size)
        assertEquals(1, snapshot.select(null, "长凳").size)
        assertEquals(0, snapshot.select(null, "不存在").size)
        assertEquals(6, snapshot.items.size)
        assertTrue(Shelf.UNREAD.accepts(Flags(saved = true)))
        assertFalse(Shelf.READ.accepts(Flags(saved = true)))
        assertTrue(Shelf.SAVED.accepts(Flags(read = true, saved = true)))
    }
}
