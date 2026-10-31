package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Pure input gate: URL/long-text routes must not query contacts/calendars. */
class NativeLocalSearchInputTest {
    @Test fun commonNamesCanSearch() {
        assertTrue(NativeLocalSearch.shouldSearchLocal("联系人"))
        assertTrue(NativeLocalSearch.shouldSearchLocal("Calendar event"))
    }

    @Test fun hanziAndPinyinAppNames() {
        assertEquals(0, NativeAppNameMatcher.rank("微信", "微信", "com.tencent.mm", "wei xin"))
        assertEquals(1, NativeAppNameMatcher.rank("微", "微信", "com.tencent.mm", "wei xin"))
        assertEquals(4, NativeAppNameMatcher.rank("weixin", "微信", "com.tencent.mm", "wei xin"))
        assertEquals(4, NativeAppNameMatcher.rank("WEI XIN", "微信", "com.tencent.mm", "wei xin"))
        assertEquals(6, NativeAppNameMatcher.rank("wx", "微信", "com.tencent.mm", "wei xin"))
        assertEquals(6, NativeAppNameMatcher.rank("jd", "京东", "com.jingdong.app.mall", "jing dong"))
        assertEquals(4, NativeAppNameMatcher.rank("wei信", "微信", "com.tencent.mm",
            "wei xin", "wei xin"))
        assertEquals(0, NativeAppNameMatcher.rank("ｑｑ", "QQ", "com.tencent.mobileqq"))
        assertEquals(3, NativeAppNameMatcher.rank("com.tencent.mm", "微信", "com.tencent.mm"))
        assertNull(NativeAppNameMatcher.rank("未知", "微信", "com.tencent.mm", "wei xin"))
    }

    @Test fun appQuerySafetyAndScopeDefaults() {
        assertTrue(SearchScopes().apps)
        assertFalse(SearchScopes().contacts)
        assertFalse(SearchScopes().calendar)
        assertFalse(SearchScopes().content)
        assertFalse(SearchScopes().memos)
        assertFalse(SearchScopes().todos)
        assertFalse(SearchScopes(content = false, memos = false, todos = false).allows("memo"))
        assertFalse(SearchScopes(content = false, memos = false, todos = false).allows("content"))
        assertFalse(SearchScopes(content = false, memos = false, todos = false).allows("todo"))
        assertTrue(NativeLocalSearch.shouldSearchLocal("微信"))
        assertTrue(NativeLocalSearch.shouldSearchLocal("weixin"))
        assertTrue(NativeLocalSearch.shouldSearchLocal("wx"))
    }

    @Test fun remoteInputsSkipLocalProviders() {
        assertFalse(NativeLocalSearch.shouldSearchLocal("https://example.com/video"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("http://example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("www.example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("file:///tmp/private"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("foo@example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("a".repeat(81)))
        assertFalse(NativeLocalSearch.shouldSearchLocal("   "))
    }

    @Test fun onlyWhitespaceMaySeparateFragmentsOfSpacedAppName() {
        assertTrue(NativeAppNameMatcher.isSpacedNameQuery("ＷＥＩ　ＸＩＮ"))
        assertTrue(NativeAppNameMatcher.isSpacedNameQuery("wei 信"))
        for (input in listOf("wei !!!", "\"wei xin\"", "wei,xin", "   ", "wei " + "x".repeat(80))) {
            assertFalse(input, NativeAppNameMatcher.isSpacedNameQuery(input))
        }
    }
}
