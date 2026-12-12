package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchPageFillRuleTest {
    private val pkg = "org.example.library"
    private val manual = NativeRouteStore.Rule("library", "馆藏搜索", "lib", "", "specifiedApp",
        "app_search", pkg, ".SearchActivity", entryType = "search_page")

    @Test fun emptyObjectOptsInOnlyItsOwnRuleAndRetainsTheCurrentQuery() {
        val automatic = manual.copy(id = "automatic", alias = "", searchPageFill = SearchPageFillSpec())
        val raw = NativeRouteStore.encode(listOf(manual, automatic))
        val root = JSONObject(raw)
        assertEquals(5, root.getInt("schemaVersion"))
        val rows = root.getJSONArray("rules")
        assertFalse(rows.getJSONObject(0).has("searchPageFill"))
        assertEquals(0, rows.getJSONObject(1).getJSONObject("searchPageFill").length())
        val rules = NativeRouteStore.decode(raw)
        assertFalse(rules[0].usesSearchPageFill)
        assertTrue(rules[1].usesSearchPageFill)
        val query = "中医 & Android 👩🏽‍💻"
        assertEquals("", NativeRouteStore.resolve(query, rules[0], rules, false).query)
        assertEquals(query, NativeRouteStore.resolve(query, rules[1], rules, false).query)
        assertEquals("", NativeRouteStore.resolve("  ", rules[1], rules, false).query)
        assertFalse(raw.contains(query))
    }

    @Test fun selectorsRoundTripThroughTheBackupArchiveWithoutChangingTheirText() {
        val configured = manual.copy(searchPageFill = SearchPageFillSpec(
            editorId = "$pkg:id/search_input", editorHint = "查找馆藏", marker = "馆藏目录",
            homeClass = ".HomeActivity", buttonId = "search_button", buttonLabel = "查书"
        ))
        val rules = NativeRouteStore.encode(listOf(configured))
        val archive = SearchBackupStore.encode(SearchBackupStore.Bundle(mapOf("rules" to rules)))
        val restored = SearchBackupStore.decode(archive)
        assertEquals(listOf(configured), NativeRouteStore.decode(restored.sections.getValue("rules")))
    }

    @Test fun legacyRulesKeepTheirBuiltInFillingAndManualPagesStayManual() {
        val wechat = manual.copy(id = "wechat", alias = "wx", packageName = "com.tencent.mm",
            targetClass = ".plugin.fts.ui.FTSMainUI")
        val qq = manual.copy(id = "qq", alias = "qq", packageName = "com.tencent.mobileqq",
            targetClass = "com.tencent.mobileqq.search.activity.UniteSearchActivity")
        val raw = NativeRouteStore.encode(listOf(wechat, qq, manual))
        assertEquals(4, JSONObject(raw).getInt("schemaVersion"))
        assertEquals(listOf(true, true, false), NativeRouteStore.decode(raw).map { it.usesSearchPageFill })
    }

    @Test fun malformedSelectorsAndFillOnAnUnrelatedRuleAreRejectedBeforeSaving() {
        val invalid = listOf(
            SearchPageFillSpec(editorId = "org.other.app:id/query"),
            SearchPageFillSpec(editorId = "$pkg:id/.*"),
            SearchPageFillSpec(editorHint = "搜索\n下一行"),
            SearchPageFillSpec(marker = "a".repeat(201)),
            SearchPageFillSpec(marker = "org.other.app:id/title"),
            SearchPageFillSpec(homeClass = "org.other.app/.Home", buttonLabel = "搜索"),
            SearchPageFillSpec(homeClass = ".Home", buttonId = "org.other.app:id/search"),
            SearchPageFillSpec(homeClass = ".Home"),
            SearchPageFillSpec(buttonLabel = "搜索")
        )
        invalid.forEach { spec ->
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.validateAll(listOf(manual.copy(searchPageFill = spec)))
            }
        }
        val wrongKinds = listOf(NativeRouteStore.defaults().first(), manual.copy(entryType = "public_activity"))
        wrongKinds.forEach { rule ->
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.encode(listOf(rule.copy(searchPageFill = SearchPageFillSpec())))
            }
        }
    }

    @Test fun importsRequireTheRightVersionAnObjectAndKnownTextFields() {
        val root = JSONObject(NativeRouteStore.encode(listOf(manual)))
        val row = root.getJSONArray("rules").getJSONObject(0)
        row.put("searchPageFill", JSONObject())
        assertThrows(IllegalArgumentException::class.java) { NativeRouteStore.decode(root.toString()) }
        root.put("schemaVersion", 5)
        for (value in listOf(JSONObject.NULL, true, JSONObject().put("editorHint", 1),
                JSONObject().put("editorId", JSONObject.NULL), JSONObject().put("query", "示例"))) {
            row.put("searchPageFill", value)
            assertThrows(IllegalArgumentException::class.java) { NativeRouteStore.decode(root.toString()) }
        }
    }
}
