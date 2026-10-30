package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules are checked before persistence; these tests require no device or installed app. */
class SearchAppSourceValidationTest {
    private fun source(kind: String = "public_intent",
                       uri: String = "",
                       action: String = "",
                       keyword: String = "query",
                       target: String? = null,
                       icon: String = "app",
                       alias: String = "map") = NativeRouteStore.Rule(
        id = "map-search",
        name = "地图搜索",
        alias = alias,
        urlTemplate = uri,
        mode = if (kind == "public_web") "system" else "specifiedApp",
        actionType = "app_search",
        packageName = "com.example.maps",
        targetClass = target,
        enabled = true,
        iconKey = icon,
        entryType = kind,
        intentAction = action,
        queryKey = keyword,
        showInDock = kind != "open_only"
    )

    @Test fun allPublicEntryKindsHaveAValidConfigurationPath() {
        val choices = listOf(
            source(),
            source(kind = "public_deeplink", uri = "examplemap://search?q={query}"),
            source(kind = "public_activity", target = "com.example.maps.SearchActivity"),
            source(kind = "public_web", uri = "https://example.com/search?q={query}"),
            source(kind = "open_only"))
        for (rule in choices) {
            NativeRouteStore.validateAll(listOf(rule))
            assertEquals(rule.entryType == "open_only", !rule.acceptsQuery)
        }
    }

    @Test fun sensitiveOrUntrustedTemplatesAreRejected() {
        val bad = listOf(
            "javascript:alert({query})", "file:///secret/{query}",
            "intent://search?q={query}", "https://user:pass@example.com/?q={query}",
            "https://example.com/?token={query}", "https://example.com/search",
            "tel://1555000/{query}", "smsto://123/{query}", "mailto://info@example.com/{query}",
            "geo://0,0?q={query}"
        )
        for (url in bad) {
            assertThrows("Expected rejection for $url", IllegalArgumentException::class.java) {
                NativeRouteStore.validateAll(listOf(source(kind = "public_deeplink", uri = url)))
            }
        }
    }

    @Test fun badPublicIntentFieldsAreRejected() {
        val bad = listOf(
            source(action = "android.intent.action.CALL"),
            source(keyword = "access_token"),
            source(kind = "open_only", keyword = "password"),
            source(kind = "public_intent", uri = "https://example.com?q={query}"),
            source(kind = "public_activity", target = "Bad Activity"),
            source(kind = "public_web", uri = "ftp://example.com/?q={query}"),
            source(alias = "unsupported alias"),
            source(icon = ""),
            source(kind = "made_up")
        )
        for (rule in bad) {
            assertThrows("Expected rejection for ${rule.entryType} / ${rule.name}",
                IllegalArgumentException::class.java) {
                NativeRouteStore.validateAll(listOf(rule))
            }
        }
    }

    @Test fun aliasesAndSourceIdsAreUniqueAcrossAllKinds() {
        val first = source()
        val second = first.copy(id = "second", name = "另一来源", alias = "MAP")
        assertThrows(IllegalArgumentException::class.java) {
            NativeRouteStore.validateAll(listOf(first, second))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeRouteStore.validateAll(listOf(first, first.copy(alias = "other")))
        }
        assertTrue(first.dockVisible)
        assertTrue(!source(kind = "open_only").dockVisible)
    }
}
