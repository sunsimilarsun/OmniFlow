package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchSourceViewPolicyTest {
    @Test fun groupingKeepsAppSearchSeparateFromShortcuts() {
        val p = SearchSourceViewPolicy
        assertEquals(p.WEB, p.group("url"))
        assertEquals(p.APP_SEARCH, p.group("app_search"))
        assertEquals(p.SHORTCUT, p.group("activity"))
        assertEquals(p.SHORTCUT, p.group("deepLink"))
        assertEquals(p.SHORTCUT, p.group("picked_shortcut"))
    }

    @Test fun filteredViewMatchesAliasesPackagesAndChineseText() {
        val p = SearchSourceViewPolicy
        assertTrue(p.visible(p.ALL, "知乎", p.WEB, "知乎", "zh",
            urlTemplate = "https://www.zhihu.com/search?q={query}"))
        assertTrue(p.visible(p.WEB, "ＺＨ", p.WEB, "知乎", "zh"))
        assertTrue(p.visible(p.APP_SEARCH, "org.example.map", p.APP_SEARCH,
            "地图", packageName = "org.example.maps"))
        assertTrue(p.visible(p.SHORTCUT, "扫码", p.SHORTCUT, "扫码", packageName = "com.example"))
        assertFalse(p.visible(p.WEB, "地图", p.APP_SEARCH, "地图"))
    }

    @Test fun invalidCategoryCannotMatchAndQueryIsNotAStoredRuleMutation() {
        val p = SearchSourceViewPolicy
        assertFalse(p.visible(-1, "", p.WEB, "Google"))
        assertFalse(p.visible(4, "", p.WEB, "Google"))
        assertFalse(p.visible(p.ALL, "", 0, "Invalid"))
        assertTrue(p.visible(p.ALL, "", p.WEB, "Google"))
        assertTrue(p.visible(p.ALL, "  ", p.WEB, "Google"))
        val original = listOf("google", "bing", "custom")
        val filtered = original.filter { p.visible(p.ALL, "b", p.WEB, it) }
        assertEquals(listOf("bing"), filtered)
        assertEquals(listOf("google", "bing", "custom"), original)
    }
}
