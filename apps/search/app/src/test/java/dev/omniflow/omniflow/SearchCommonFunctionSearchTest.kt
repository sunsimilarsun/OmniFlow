package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Saved route semantics, with no Android transliterator or installed applications. */
class SearchCommonFunctionSearchTest {
    private fun scan() = SearchEntryCatalog.toRule(SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" })

    @Test fun savedScanSupportsCommonWordsWithoutChangingTheUserAliasOrDependingOnIcu() {
        val rule = scan().copy(alias = "my_qr")
        for (query in listOf("扫一扫", "扫码", "支付宝扫码", "zfb", "alipay", "my_qr")) {
            val matches = NativeLocalSearch.configuredShortcuts(query, listOf(rule))
            assertEquals(query, listOf(rule.id), matches.map { it.routeRuleId })
            assertEquals(rule, matches.single().configuredRule)
            assertEquals("my_qr", matches.single().configuredRule?.alias)
        }
    }

    @Test fun renamedKnownTargetKeepsSearchWordsButAChangedTargetDoesNotInheritThem() {
        val original = scan().copy(name = "我的入口", alias = "mine")
        assertEquals(original.id, NativeLocalSearch.configuredShortcuts("支付宝扫码", listOf(original)).single().routeRuleId)
        val changedTarget = original.copy(urlTemplate = "alipays://platformapi/startapp?saId=20000056")
        val otherApp = original.copy(packageName = "org.example.tools", urlTemplate = "example://scan")
        for (query in listOf("扫码", "支付宝扫码")) {
            assertTrue(query, NativeLocalSearch.configuredShortcuts(query, listOf(changedTarget, otherApp)).isEmpty())
        }
    }

    @Test fun matchingTheTitleDoesNotTurnAnUnrelatedRouteIntoTheKnownScanFunction() {
        val unrelated = scan().copy(packageName = "org.example.tools", urlTemplate = "example://scan")
        assertTrue(SearchEntryCatalog.commonSearchFields(unrelated).isEmpty())
        assertTrue(NativeLocalSearch.configuredShortcuts("扫码", listOf(unrelated)).isEmpty())
        assertEquals(unrelated.id, NativeLocalSearch.configuredShortcuts("扫一扫", listOf(unrelated)).single().routeRuleId)
    }

    @Test fun disabledKnownFunctionStillCannotBecomeARunnableResult() {
        assertTrue(NativeLocalSearch.configuredShortcuts("支付宝扫码", listOf(scan().copy(enabled = false))).isEmpty())
    }
}
