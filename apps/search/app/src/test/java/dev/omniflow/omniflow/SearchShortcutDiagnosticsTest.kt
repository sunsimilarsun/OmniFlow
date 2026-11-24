package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchShortcutDiagnosticsTest {
    private val owner = "com.eg.android.AlipayGphone"
    private fun system(status: String, response: String, host: String = "granted", returned: Int = 0) =
        NativeShortcutSearch.Snapshot(emptyList(), status, returnedCount = returned,
            diagnostics = NativeShortcutSearch.Diagnostics(response = response, hostPermission = host))
    private fun data(system: NativeShortcutSearch.Snapshot, scan: NativeStaticShortcuts.Scan = NativeStaticShortcuts.Scan(),
                     locals: List<SearchShortcutDiagnostics.Local> = emptyList(), pending: Boolean = false) =
        SearchAppShortcuts.Data(emptyList(), system.status, listOf("untrusted://secret?query=private"), false, pending,
            SearchShortcutDiagnostics.Report(owner, system, scan, locals))

    @Test fun permissionDenialNeverClaimsThePublisherReturnedZero() {
        val loaded = data(system("host_permission_required", "not_queried", "denied"))
        val report = SearchShortcutDiagnostics.text(owner, loaded)
        assertTrue(report.contains("尚未查询"))
        assertTrue(report.contains("返回数量未知"))
        assertFalse(report.contains("系统返回 0"))
        assertFalse(report.contains("应用没有"))
        assertFalse(report.contains("untrusted://"))
    }

    @Test fun nullEmptyAndFullyFilteredResponsesRemainDifferent() {
        val missing = SearchShortcutDiagnostics.systemSummary(system("empty", "null"))
        val empty = SearchShortcutDiagnostics.systemSummary(system("empty", "list"))
        val filtered = SearchShortcutDiagnostics.systemSummary(system("empty", "list", returned = 2))
        assertTrue(missing.contains("null"))
        assertTrue(empty.contains("查询返回 0"))
        assertTrue(filtered.contains("返回 2 项，过滤后"))
        assertFalse(missing == empty || empty == filtered)
    }

    @Test fun queryRejectionDoesNotInventMissingHostPermission() {
        val rejected = SearchShortcutDiagnostics.systemSummary(system("host_permission_required", "not_queried"))
        val unknown = SearchShortcutDiagnostics.systemSummary(system("host_permission_required", "not_queried", "unknown"))
        assertTrue(rejected.contains("系统拒绝本次查询"))
        assertFalse(rejected.contains("未获实际读取资格"))
        assertTrue(unknown.contains("资格检查未成功"))
    }

    @Test fun permissionFailuresAfterQueryDoNotInventUnqueriedOrFilteredZero() {
        fun stopped(stage: String, response: String) = system("host_permission_required", response, "denied", 3)
            .let { it.copy(diagnostics = it.diagnostics.copy(failureStage = stage)) }
        val beforeFallback = SearchShortcutDiagnostics.systemDetails(stopped("fallback_permission", "not_queried"))
        val afterNull = SearchShortcutDiagnostics.systemDetails(stopped("permission_after_query", "null"))
        val afterList = SearchShortcutDiagnostics.systemDetails(stopped("permission_after_query", "list"))
        assertTrue(beforeFallback.contains("扩展查询被拒"))
        assertFalse(beforeFallback.contains("尚未查询"))
        assertTrue(afterNull.contains("查询后资格复查"))
        assertFalse(afterNull.contains("尚未查询"))
        assertTrue(afterList.contains("原始返回 3"))
        assertTrue(afterList.contains("有效项尚未核验"))
        assertFalse(afterList.contains("有效去重 0"))
    }

    @Test fun staticEmptyStagesAreNotCollapsedIntoNoShortcuts() {
        fun scan(d: NativeStaticShortcuts.Diagnostics, launchers: Int = 0, files: Int = 0) =
            NativeStaticShortcuts.Scan(visibleLaunchers = launchers, metadataFiles = files, diagnostics = d)
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "timeout"))).contains("超时"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "query_failed"))).contains("失败"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "completed"))).contains("未查到可见启动组件"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "completed", returnedActivities = 1, skippedActivities = 1))).contains("均被过滤"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "completed", returnedActivities = 1, missingMetadata = 1), 1)).contains("未提供快捷方式元数据"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "completed", returnedActivities = 1), 1, 1)).contains("没有快捷方式声明"))
        assertTrue(SearchShortcutDiagnostics.staticSummary(scan(NativeStaticShortcuts.Diagnostics(status = "completed", returnedActivities = 1, resourceFailures = 1), 1, 1)).contains("资源读取失败"))
    }

    @Test fun localCorruptionAndBlockedImportKeepUnknownCountsAndDoNotExportRules() {
        val loaded = data(system("empty", "list"), locals = listOf(
            SearchShortcutDiagnostics.Local("configured", "read_failed"),
            SearchShortcutDiagnostics.Local("imported", "blocked", 2)))
        val report = SearchShortcutDiagnostics.text(owner, loaded)
        assertTrue(report.contains("手动/目录规则：读取失败，数量未知"))
        assertTrue(report.contains("匹配 2，规则库未读成功"))
        assertFalse(report.contains("untrusted://"))
    }

    @Test fun pendingAndFailedTransportDoNotClaimCompletedEmptyDiscovery() {
        val loaded = data(system("pending", "not_queried", "unknown"), pending = true)
        assertTrue(SearchShortcutDiagnostics.summary(loaded).contains("正在读取"))
        assertFalse(SearchShortcutDiagnostics.summary(loaded).contains("本次未读取到"))
        assertTrue(SearchShortcutDiagnostics.text(owner, loaded, "整体读取超时").contains("未完成的来源数量未知"))
        assertFalse(SearchShortcutDiagnostics.text(owner, null, "读取失败").contains("系统返回 0"))
    }
}
