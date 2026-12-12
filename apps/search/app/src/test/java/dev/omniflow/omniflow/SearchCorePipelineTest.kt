package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchCorePipelineTest {
    private val aliases = mapOf("g" to "google", "wx" to "wechat", "yt" to "youtube")

    @Test fun namedSourcesPreservePayloadAndRefuseAmbiguousTargets() {
        val names = sequenceOf("Maps" to "maps", "Maps CN" to "cn", "地图" to "cn", "地图" to "other")
        val command = SearchQueryParser.parseNamed("@maps CN  g 上海 & 虹桥", names)
        assertEquals(SearchQueryParser.Kind.COMMAND, command.kind)
        assertEquals("cn", command.sourceId)
        assertEquals("g 上海 & 虹桥", command.text)
        assertNull(SearchQueryParser.parseNamed("@地图 上海", names).sourceId)
        assertNull(SearchQueryParser.parseNamed("@MapsX 上海", names).sourceId)
        assertEquals(SearchQueryParser.Kind.SOURCE_SELECT, SearchQueryParser.parseNamed("@Maps", names).kind)
    }

    @Test fun longestNameIsReservedBeforeFilteringDisabledOrDuplicateIdentities() {
        val names = sequenceOf("地图" to "short", "地图 搜索" to "off", "地图 搜索" to "live")
        val live = SearchQueryParser.parseNamed("@地图 搜索  公园", names) { it != "off" }
        assertEquals(SearchQueryParser.Kind.COMMAND, live.kind)
        assertEquals("live", live.sourceId)
        assertEquals("公园", live.text)
        val blocked = SearchQueryParser.parseNamed("@地图 搜索 公园", names) { it == "short" }
        assertEquals(SearchQueryParser.Kind.SOURCE_SELECT, blocked.kind)
        assertNull(blocked.sourceId)
        assertEquals("公园", blocked.text)
        assertTrue(blocked.terms.isEmpty())
    }

    @Test fun unresolvedNamedSourcesKeepAnInertPreviewOnly() {
        val names = sequenceOf("地图" to "maps", "地图 搜索" to "a", "地图 搜索" to "b")
        for (query in listOf("@地图 搜索  g 上海 & 虹桥", "@未配置  g 上海 & 虹桥")) {
            val unresolved = SearchQueryParser.parseNamed(query, names)
            assertEquals(SearchQueryParser.Kind.SOURCE_SELECT, unresolved.kind)
            assertNull(unresolved.sourceId)
            assertEquals("g 上海 & 虹桥", unresolved.text)
            assertTrue(unresolved.terms.isEmpty())
        }
        for (query in listOf("@", "@未配置", "@地图 搜索", "@地图 \u0000词", "@地图 " + "词".repeat(8192))) {
            val parsed = SearchQueryParser.parseNamed(query, names)
            assertEquals(SearchQueryParser.Kind.SOURCE_SELECT, parsed.kind)
            assertTrue(parsed.text.isEmpty())
        }
    }

    @Test fun commandAliasesAreExplicitAndCaseInsensitive() {
        val parsed = SearchQueryParser.parse("WX   扫一扫", aliases)
        assertEquals(SearchQueryParser.Kind.COMMAND, parsed.kind)
        assertEquals("wechat", parsed.sourceId)
        assertEquals("扫一扫", parsed.text)
        assertEquals(SearchQueryParser.Kind.SOURCE_SELECT,
            SearchQueryParser.parse("g", aliases).kind)
        assertEquals(SearchQueryParser.Kind.TEXT,
            SearchQueryParser.parse("unknown search", aliases).kind)
    }

    @Test fun urlsAndFormulasTakePrecedenceAndAreNeverTreatedAsCommands() {
        assertEquals(SearchQueryParser.Kind.URL,
            SearchQueryParser.parse("https://example.org/a?q=1", aliases).kind)
        assertEquals(SearchQueryParser.Kind.URL,
            SearchQueryParser.parse("www.example.org", aliases).kind)
        val result = SearchQueryParser.parse("1+2*3", aliases) { it == "1+2*3" }
        assertEquals(SearchQueryParser.Kind.FORMULA, result.kind)
        assertNull(result.sourceId)
    }

    @Test fun multiKeywordParsingIsBoundedAndPreservesOriginalPayload() {
        val query = SearchQueryParser.parse("数学， 高考; 圆锥曲线、压轴题", aliases)
        assertEquals(SearchQueryParser.Kind.TEXT, query.kind)
        assertEquals(listOf("数学", "高考", "圆锥曲线", "压轴题"), query.terms)
        assertEquals("数学， 高考; 圆锥曲线、压轴题", query.text)
        // Since 0.26.0 the parser rejects over-limit local queries; it must not silently truncate.
        val payload = List(30) { "词$it" }.joinToString(" ")
        val rejected = SearchQueryParser.parse(payload)
        assertTrue(rejected.terms.isEmpty())
        assertNotNull(rejected.error)
        assertEquals(payload, rejected.text) // explicit external searches keep their original text
        val boundary = SearchQueryParser.parse(List(16) { "词$it" }.joinToString(" "))
        assertEquals(16, boundary.terms.size)
        assertNull(boundary.error)
    }

    private data class Hit(val id: String, val kind: String, val title: String,
                           val subtitle: String, val rank: Int = 100)
    private fun order(query: String, hits: List<Hit>): List<Hit> =
        UnifiedSearchRanking.order(hits, query, { it.id }, { it.kind }, { it.title },
            { it.subtitle }, { it.rank })

    @Test fun mixedResultsAreGloballyOrderedNotGroupedByKind() {
        val hits = listOf(
            Hit("app", "app", "微信", "应用", 0),
            Hit("contact", "contact", "扫一扫", "联系人"),
            Hit("shortcut", "shortcut", "扫一扫", "微信 · 动态", 2),
            Hit("settings", "setting", "扫一扫设置", "系统设置", 20)
        )
        val sorted = order("扫一扫", hits)
        assertEquals(listOf("shortcut", "contact", "settings", "app"), sorted.map { it.id })
    }

    @Test fun mixedTermsUseTitleAndSubtitleWithoutExecutingActions() {
        val hits = listOf(
            Hit("app", "app", "微信", "应用", 0),
            Hit("shortcut", "shortcut", "扫一扫", "微信 · 动态", 4)
        )
        assertEquals("shortcut", order("微信 扫一扫", hits).first().id)
    }

    @Test fun duplicateKeysAreRemovedAfterRankingAndInvalidLimitFails() {
        val hits = listOf(
            Hit("same", "app", "搜索", "低匹配", 100),
            Hit("same", "shortcut", "扫一扫", "高匹配", 0),
            Hit("other", "contact", "联系人", "", 100)
        )
        assertEquals(listOf("same"), order("扫一扫", hits).map { it.id })
        assertEquals("扫一扫", order("扫一扫", hits).first().title)
        assertThrows(IllegalArgumentException::class.java) {
            UnifiedSearchRanking.order(hits, "x", { it.id }, { it.kind },
                { it.title }, { it.subtitle }, { it.rank }, limit = 0)
        }
    }

    @Test fun spacedPinyinKeepsFullAppMatchButRejectsPartialOrUnrelatedHits() {
        val full = Hit("wechat", "app", "微信", "应用 · 全拼精确",
            NativeAppNameMatcher.rank("wei xin", "微信", "com.example.msg", "wei xin")!!)
        val partial = Hit("weituan", "app", "微团", "应用 · 全拼前缀", 5)
        val contact = Hit("contact", "contact", "微", "联系人", 0)
        val result = UnifiedSearchRanking.order(listOf(partial, contact, full, full), "wei xin",
            { it.id }, { it.kind }, { it.title }, { it.subtitle }, { it.rank },
            fullQueryAppHits = setOf(full))
        assertEquals(listOf(full), result)
        assertTrue(order("wei missing", listOf(partial)).isEmpty())
    }
}
