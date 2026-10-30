package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchUpgradeCompatibilityTest {
    @Test fun singleHanQueryRetainsThePriorContactAndShortcutFix() {
        assertTrue(NativeLocalSearch.shortQueryAllowed("王"))
        assertTrue(NativeLocalSearch.shortQueryAllowed("扫"))
        assertFalse(NativeLocalSearch.shortQueryAllowed("a"))
        assertFalse(NativeLocalSearch.shortQueryAllowed(""))
        assertEquals("permission_denied", NativeLocalSearch.providerState(true, false, "王"))
        assertEquals("disabled", NativeLocalSearch.providerState(false, true, "王"))
    }

    @Test fun storedV1RulesDecodeTogetherAndRoundTripAsV2WithoutDroppingRows() {
        val raw = """{"schemaVersion":1,"rules":[
            {"id":"web","name":"网页","mode":"system","urlTemplate":"https://example.org?q={query}"},
            {"id":"search","name":"应用搜索","alias":"find","mode":"specifiedApp",
             "actionType":"appSearch","packageName":"org.example.app","targetClass":"org.example.app.Find"},
            {"id":"scan","name":"扫一扫","alias":"scan","mode":"specifiedApp",
             "actionType":"deepLink","packageName":"org.example.app","urlTemplate":"exampleapp://scan"}
        ]}"""
        val decoded = NativeRouteStore.decode(raw)
        assertEquals(listOf("web", "search", "scan"), decoded.map { it.id })
        assertEquals("public_activity", decoded[1].entryType)
        assertEquals("exampleapp://scan", decoded[2].urlTemplate)
        assertEquals(decoded, NativeRouteStore.decode(NativeRouteStore.encode(decoded)))
    }

    private fun legacySearch() = NativeRouteStore.Rule("search", "应用搜索", "find", "",
        "specifiedApp", "appSearch", "org.example.app", "org.example.app.Find")

    @Test fun legacySearchRetainsIdentityTargetAndKeywordTransport() {
        val before = legacySearch()
        val after = NativeRouteStore.upgradeLegacyRule(before)
        NativeRouteStore.validateAll(listOf(after))
        assertEquals(before.id, after.id)
        assertEquals(before.packageName, after.packageName)
        assertEquals(before.targetClass, after.targetClass)
        assertEquals("public_activity", after.entryType)
        assertEquals("android.intent.action.SEARCH", after.intentAction)
        assertEquals("中文 & 搜索", NativeRouteStore.resolve("中文 & 搜索", after, listOf(after), false).query)
        assertEquals(after, NativeRouteStore.upgradeLegacyRule(after))
    }

    @Test fun malformedLegacySearchIsRejectedWithoutGuessingAnotherTarget() {
        for (bad in listOf(legacySearch().copy(mode = "system"),
            legacySearch().copy(targetClass = null),
            legacySearch().copy(urlTemplate = "https://example.org"),
            legacySearch().copy(intentAction = "other.ACTION"))) {
            assertThrows(IllegalArgumentException::class.java) { NativeRouteStore.upgradeLegacyRule(bad) }
        }
    }

    private fun deepLink() = NativeRouteStore.Rule("scan", "扫一扫", "scan",
        "exampleapp://scan", "specifiedApp", "deepLink", "org.example.app")

    @Test fun legacyDeepLinkStaysAKeywordFreeShortcutAndRejectsStaleTargets() {
        val rule = deepLink()
        NativeRouteStore.validateAll(listOf(rule))
        assertFalse(rule.acceptsQuery)
        assertFalse(rule.dockVisible)
        val selected = NativeLocalSearch.configuredShortcuts("扫一扫", listOf(rule)).single()
        val resolved = NativeLocalSearch.configuredRoute(listOf(rule), selected)
        assertEquals(rule.urlTemplate, resolved.url)
        assertEquals("", resolved.query)
        for (changed in listOf(rule.copy(urlTemplate = "exampleapp://pay"),
            rule.copy(packageName = "org.other.app"), rule.copy(enabled = false))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeLocalSearch.configuredRoute(listOf(changed), selected)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeLocalSearch.configuredRoute(listOf(rule), selected.copy())
        }
    }

    @Test fun deepLinkCannotBecomeAnUnboundOrDangerousAction() {
        for (bad in listOf(deepLink().copy(mode = "system"),
            deepLink().copy(urlTemplate = "javascript:alert(1)"),
            deepLink().copy(urlTemplate = "exampleapp://scan?q={query}"),
            deepLink().copy(urlTemplate = "exampleapp://scan?token=private"))) {
            assertThrows(IllegalArgumentException::class.java) { NativeRouteStore.validateAll(listOf(bad)) }
        }
    }

    @Test fun openOnlyEntriesAreSearchableButNeverAcceptKeywordsOrEnterDock() {
        val rule = NativeRouteStore.Rule("open", "示例应用", "example", "", "specifiedApp",
            "app_search", "org.example.app", entryType = "open_only")
        val selected = NativeLocalSearch.configuredShortcuts("示例", listOf(rule)).single()
        assertEquals("", NativeLocalSearch.configuredRoute(listOf(rule), selected).query)
        assertFalse(rule.acceptsQuery)
        assertFalse(rule.dockVisible)
    }

    @Test fun everyAppSearchMethodValidatesAliasesAndIcons() {
        val rule = NativeRouteStore.upgradeLegacyRule(legacySearch()).copy(
            entryType = "public_intent", targetClass = null)
        for (type in listOf("public_intent", "open_only")) {
            val entry = rule.copy(entryType = type,
                intentAction = if (type == "open_only") "" else rule.intentAction)
            for (bad in listOf(entry.copy(alias = "bad alias"),
                entry.copy(iconKey = "x".repeat(33)))) {
                assertThrows(IllegalArgumentException::class.java) { NativeRouteStore.validateAll(listOf(bad)) }
            }
        }
    }
}
