package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchCatalogTrialPolicyTest {
    private val scan = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }
    private val returned = SearchCatalogTrialPolicy.Journey.RETURNED

    @Test fun confirmationNeedsSuccessfulHandoffDepartureAndReturnNotRotationOrRefresh() {
        var journey = SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE
        repeat(3) {
            journey = journey.paused().resumed()
            assertFalse(SearchCatalogTrialPolicy.canConfirm(scan, scan, "", journey, true))
        }
        journey = journey.userLeaving().paused()
        assertFalse(SearchCatalogTrialPolicy.canConfirm(scan, scan, "", journey, true))
        journey = SearchCatalogTrialPolicy.Journey.valueOf(journey.name).resumed()
        assertTrue(SearchCatalogTrialPolicy.canConfirm(scan, scan, "", journey, true))
        assertFalse(SearchCatalogTrialPolicy.canConfirm(scan, scan, "", journey, false))
        assertFalse(SearchCatalogTrialPolicy.canConfirm(null, scan, "", journey, true))
        // A platform can save after user-leave, before pause; that departure still survives recreation.
        val leaving = SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE.userLeaving()
        assertEquals(returned, SearchCatalogTrialPolicy.Journey.valueOf(leaving.name).resumed())
    }

    @Test fun proofBindsEveryTargetFieldAndTheActualSearchKeyword() {
        val search = SearchEntryCatalog.Entry("search:example", "例子搜索", "说明", "关键词",
            SearchEntryCatalog.Kind.APP_SEARCH, "example://search?q={query}", "org.example.app",
            "org.example.app.Search", NativeAppSearchDiscovery.Evidence.ACTION_SEARCH, "example")
        val changed = listOf(search.copy(key = "other"), search.copy(kind = SearchEntryCatalog.Kind.APP_FUNCTION),
            search.copy(urlTemplate = "example://other?q={query}"), search.copy(packageName = "org.other.app"),
            search.copy(targetClass = "org.example.app.Other"), search.copy(adapterId = "other"),
            search.copy(protocolEvidence = NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO))
        changed.forEach {
            assertFalse(it.toString(), SearchCatalogTrialPolicy.canConfirm(search, it, "g 咖啡 & 茶", returned, true))
        }
        assertTrue(SearchCatalogTrialPolicy.canConfirm(search,
            search.copy(title = "新名称", detail = "新说明", keywords = "新关键词"), "g 咖啡 & 茶", returned, true))
        assertFalse(SearchCatalogTrialPolicy.canConfirm(search, search, " ", returned, true))
    }

    @Test fun staticDeclarationFingerprintIsPartOfTheProof() {
        val ref = StaticShortcutPolicy.Ref("org.example.app", "org.example.app.Main", "scan",
            "a".repeat(64), "扫一扫", "例子")
        val entry = scan.copy(key = "static:" + ref.key, staticRef = ref)
        assertTrue(SearchCatalogTrialPolicy.canConfirm(entry, entry, "", returned, true))
        assertFalse(SearchCatalogTrialPolicy.canConfirm(entry,
            entry.copy(staticRef = ref.copy(fingerprint = "b".repeat(64))), "", returned, true))
    }

    @Test fun fixedCandidateDefinitionMustStillMatchButNeedsNoSecondVisibilityProbe() {
        SearchCatalogTrialPolicy.requireCurrentFunction(scan)
        SearchCatalogTrialPolicy.requireCurrentFunction(scan.copy(title = "自定义显示名"))
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.requireCurrentFunction(scan.copy(urlTemplate = "alipays://changed"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.requireCurrentFunction(scan, emptyList())
        }
    }

    @Test fun addingTwiceReusesTheEnabledRouteAndKeepsUserSettings() {
        val first = SearchCatalogTrialPolicy.save(scan, emptyList())
        assertEquals(SearchCatalogTrialPolicy.SaveAction.ADDED, first.action)
        val personalized = first.rules.single().copy(name = "扫码", alias = "scan", iconKey = "star", showInDock = true)
        val again = SearchCatalogTrialPolicy.save(scan, listOf(personalized))
        assertEquals(SearchCatalogTrialPolicy.SaveAction.EXISTING, again.action)
        assertEquals(listOf(personalized), again.rules)
    }

    @Test fun disabledRouteRequiresExplicitRestoreAndPreservesIdAndAllUserFields() {
        val disabled = SearchEntryCatalog.toRule(scan).copy(id = "keep-id", name = "我的扫码", alias = "scan",
            enabled = false, iconKey = "star", showInDock = true)
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.save(scan, listOf(disabled))
        }
        val restored = SearchCatalogTrialPolicy.save(scan, listOf(disabled), disabled.id)
        assertEquals(SearchCatalogTrialPolicy.SaveAction.REENABLED, restored.action)
        assertEquals(listOf(disabled.copy(enabled = true)), restored.rules)
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.save(scan, listOf(disabled.copy(id = "replacement")), disabled.id)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.save(scan, emptyList(), disabled.id)
        }
    }

    @Test fun ambiguousDisabledRoutesAreNeverSelectedArbitrarily() {
        val first = SearchEntryCatalog.toRule(scan).copy(enabled = false)
        val second = first.copy(id = "second", name = "另一个扫码")
        assertThrows(IllegalArgumentException::class.java) {
            SearchCatalogTrialPolicy.save(scan, listOf(first, second), first.id)
        }
        val current = listOf(first, second.copy(enabled = true))
        assertEquals(current, SearchCatalogTrialPolicy.save(scan, current, first.id).rules)
    }
}
