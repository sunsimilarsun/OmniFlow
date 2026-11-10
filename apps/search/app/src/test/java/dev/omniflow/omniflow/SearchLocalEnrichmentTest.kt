package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchLocalEnrichmentTest {
    private fun item(kind: String, title: String) = NativeLocalSearch.Item(kind, title, title)
    private fun batch(items: List<NativeLocalSearch.Item>, status: String = "available",
                      verified: Set<NativeLocalSearch.Item> = items.toSet(), warnings: List<String> = emptyList()) =
        NativeLocalSearch.JointResult(NativeLocalSearch.Result(items, false, false,
            appDiscoveryStatus = status, pickedShortcutStatus = status, configuredShortcutsStatus = status), verified, warnings)

    @Test fun oneFailedSourceKeepsOnlyItsFirstRowsWhileOtherSourcesImprove() {
        val oldApp = item("app", "旧应用")
        val oldPicked = item("picked_shortcut", "我的入口")
        val newApp = item("app", "拼音应用")
        val current = batch(listOf(newApp)).let { it.copy(result = it.result.copy(pickedShortcutStatus = "query_failed")) }
        val result = SearchLocalEnrichment.reconcile(batch(listOf(oldApp, oldPicked)), current)
        assertEquals(listOf(newApp, oldPicked), result.result.items)
        assertEquals(setOf(newApp, oldPicked), result.verifiedMatches)
        assertEquals("query_failed", result.result.pickedShortcutStatus)
        assertEquals("available", result.result.appDiscoveryStatus)
        assertTrue(result.warnings.single().contains("已保留先返回的结果"))
    }

    @Test fun allTemporaryFailureKindsRetainBoundTargetsAndOnlyTheirVerifiedEvidence() {
        val rule = NativeRouteStore.Rule("scan", "扫一扫", "scan", "", "specifiedApp", "activity",
            "example.target", "example.target.Scan")
        val app = item("app", "应用")
        val picked = item("picked_shortcut", "选择入口")
        val configured = item("configured_shortcut", "扫一扫").bindConfiguredRoute(rule)
        val contact = item("contact", "联系人")
        val first = batch(listOf(app, picked, configured), verified = setOf(app, configured), warnings = listOf("首批有界"))
        for (failure in listOf("query_failed", "service_unavailable", "timeout")) {
            val result = SearchLocalEnrichment.reconcile(first, batch(listOf(contact), failure))
            assertEquals(listOf(contact, app, picked, configured), result.result.items)
            assertEquals(setOf(contact, app, configured), result.verifiedMatches)
            assertSame(configured, result.result.items.last())
            assertSame(rule, result.result.items.last().configuredRule)
            assertEquals(failure, result.result.configuredShortcutsStatus)
            assertTrue(result.warnings.contains("首批有界"))
        }
    }

    @Test fun successfulEmptyDisabledAndDeniedReadsNeverRestoreOldRows() {
        val first = batch(listOf(item("app", "应用"), item("picked_shortcut", "入口"), item("configured_shortcut", "动作")))
        for (status in listOf("available", "empty", "disabled", "permission_denied", "host_permission_required", "not_searched")) {
            val current = batch(emptyList(), status)
            assertSame(status, current, SearchLocalEnrichment.reconcile(first, current))
            assertTrue(SearchLocalEnrichment.reconcile(first, current).result.items.isEmpty())
        }
        val switchedOff = batch(emptyList(), "query_failed").let { it.copy(result = it.result.copy(appsEnabled = false)) }
        assertSame(switchedOff, SearchLocalEnrichment.reconcile(first, switchedOff))
    }

    @Test fun successfulReplacementAndMissingFirstBatchStayAuthoritative() {
        val old = item("configured_shortcut", "旧动作")
        val replacement = item("configured_shortcut", "新动作")
        val current = batch(listOf(replacement))
        assertSame(current, SearchLocalEnrichment.reconcile(batch(listOf(old)), current))
        assertSame(current, SearchLocalEnrichment.reconcile(null, current))
        val failure = batch(emptyList(), "query_failed")
        assertSame(failure, SearchLocalEnrichment.reconcile(batch(emptyList()), failure))
    }
}
