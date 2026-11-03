package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class NativeAppSearchDiscoveryTest {
    @Test fun typedStandardQuerySurvivesRuleRoundTripAndUsesSearchViewFields() {
        val selected = NativeRouteStore.Rule("apps", "应用", "in", "", "specifiedApp",
            "app_search", "org.example.search", "org.example.search.FindActivity", iconKey = "app",
            entryType = "public_activity", intentAction = android.content.Intent.ACTION_SEARCH)
        val rule = NativeRouteStore.decode(NativeRouteStore.encode(listOf(selected))).single()
        val typed = "咖啡 A+B & 50%#? 🎵"
        val direct = NativeRouteStore.resolve(typed, rule, listOf(rule), false)
        val alias = NativeRouteStore.resolve("in $typed", rule, listOf(rule), true)
        for (route in listOf(direct, alias)) {
            assertEquals(mapOf("query" to typed, "user_query" to typed),
                NativeAppSearchDiscovery.keywordExtras(rule.intentAction, rule.queryKey, route.query))
        }
    }

    @Test fun customContractSendsOnlyItsDeclaredKeywordField() {
        val typed = "二次搜索 胶片"
        assertEquals(mapOf("term" to typed),
            NativeAppSearchDiscovery.keywordExtras("org.example.search.SEARCH", "term", typed))
        assertEquals(mapOf("q" to typed),
            NativeAppSearchDiscovery.keywordExtras(android.content.Intent.ACTION_SEARCH, "q", typed))
    }

    @Test fun normalizerDeduplicatesAndPrefersSearchableMetadata() {
        val p = "org.example.search"
        val c = "org.example.search.FindActivity"
        val entries = listOf(
            NativeAppSearchDiscovery.Endpoint(p, c, "Sample", NativeAppSearchDiscovery.Evidence.ACTION_SEARCH),
            NativeAppSearchDiscovery.Endpoint(p, c, "Sample", NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO),
            NativeAppSearchDiscovery.Endpoint("invalid", "Missing", "Bad", NativeAppSearchDiscovery.Evidence.ACTION_SEARCH),
            NativeAppSearchDiscovery.Endpoint("com.other.app", "com.other.app.Find", "另一个", NativeAppSearchDiscovery.Evidence.ACTION_SEARCH)
        )
        val unique = NativeAppSearchDiscovery.normalize(entries)
        assertEquals(2, unique.size)
        assertEquals(NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO,
            unique.single { it.packageName == p }.evidence)
    }

    @Test fun appSearchRouteUsesQueryButNeverBuildsUrlOrDeepLink() {
        val rule = NativeRouteStore.Rule(
            "sample", "示例应用搜索", "sample", "", "specifiedApp", "app_search",
            "org.example.search", "org.example.search.FindActivity", iconKey = "app", entryType = "public_activity", intentAction = "android.intent.action.SEARCH")
        NativeRouteStore.validateAll(listOf(rule))
        val route = NativeRouteStore.resolve("  圆锥 曲线  ", rule, listOf(rule), false)
        assertEquals("", route.url)
        assertEquals("圆锥 曲线", route.query)
        assertEquals("app_search", route.rule.actionType)
    }

    @Test fun appSearchRulesRejectMissingClassWrongModeAndUriTemplate() {
        val base = NativeRouteStore.Rule(
            "id", "应用内搜索", "", "", "specifiedApp", "app_search",
            "org.example.search", "org.example.search.FindActivity", iconKey = "app", entryType = "public_activity", intentAction = "android.intent.action.SEARCH")
        for (bad in listOf(
            base.copy(mode = "system"),
            base.copy(targetClass = null),
            base.copy(urlTemplate = "https://example.com/search?q={query}"),
            base.copy(packageName = "wrong package")
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.validateAll(listOf(bad))
            }
        }
    }
}
