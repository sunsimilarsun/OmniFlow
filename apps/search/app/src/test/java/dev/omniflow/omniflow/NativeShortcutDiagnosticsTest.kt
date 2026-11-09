package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowLauncherApps
import org.robolectric.util.ReflectionHelpers

/** Synthetic platform responses exercise the production Source, filtering and cache together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [DiagnosticShortcutLauncherShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeShortcutDiagnosticsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.diagnostics"

    @Before fun prepare() { DiagnosticShortcutLauncherShadow.resetFixture(); NativeShortcutSearch.invalidate() }
    @After fun cleanup() { DiagnosticShortcutLauncherShadow.resetFixture(); NativeShortcutSearch.invalidate() }

    private fun shortcut(id: String, pkg: String = owner, disabled: Boolean = false): ShortcutInfo {
        val context = object : ContextWrapper(app) { override fun getPackageName() = pkg }
        return ShortcutInfo.Builder(context, id).setShortLabel("入口 $id")
            .setActivity(ComponentName(pkg, "$pkg.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(pkg, "$pkg.Entry")))
            .build().also {
                // Android's public builder cannot create a disabled published shortcut.
                if (disabled) ReflectionHelpers.setField(it, "mFlags", 64)
            }
    }

    private fun snapshot() = NativeShortcutSearch.snapshotForPackage(app, owner)

    @Test fun deniedHostIsNotAQueryReturningZero() {
        DiagnosticShortcutLauncherShadow.allowed = false
        val result = snapshot()
        assertEquals("host_permission_required", result.status)
        assertEquals("not_queried", result.diagnostics.response)
        assertEquals("denied", result.diagnostics.hostPermission)
        assertEquals("permission_before_query", result.diagnostics.failureStage)
        val serial = (app.getSystemService(Context.USER_SERVICE) as UserManager)
            .getSerialNumberForUser(Process.myUserHandle()).takeIf { it >= 0 }
        assertEquals(serial, result.diagnostics.profileSerial)
        assertNotNull(result.diagnostics.activeAssistant)
        assertFalse(result.diagnostics.cacheHit)
        assertEquals(0, result.queryFlags)
        assertTrue(DiagnosticShortcutLauncherShadow.requests.isEmpty())
    }

    @Test fun platformNullAndActualEmptyListRemainDistinguishable() {
        DiagnosticShortcutLauncherShadow.rows = null
        val noResponse = snapshot()
        assertEquals("empty", noResponse.status)
        assertEquals("null", noResponse.diagnostics.response)
        assertEquals(0, noResponse.returnedCount)
        NativeShortcutSearch.invalidate()
        DiagnosticShortcutLauncherShadow.rows = emptyList()
        val empty = snapshot()
        assertEquals("empty", empty.status)
        assertEquals("list", empty.diagnostics.response)
        assertEquals("granted", empty.diagnostics.hostPermission)
        assertEquals(0, empty.returnedCount)
        assertNull(empty.diagnostics.failureStage)
        assertEquals(listOf(owner, owner), DiagnosticShortcutLauncherShadow.requests.map { it.first })
    }

    @Test fun rawRowsAreAccountedForByDisjointSourceAndCacheFilters() {
        val valid = shortcut("scan")
        val invalid = shortcut("invalid").also { ReflectionHelpers.setField(it, "mId", "") }
        DiagnosticShortcutLauncherShadow.rows = listOf(valid, valid, invalid, shortcut("disabled", disabled = true),
            shortcut("foreign", "org.example.other", disabled = true))
        val result = snapshot()
        assertEquals(5, result.returnedCount)
        assertEquals(1, result.usableCount)
        assertEquals(listOf("scan"), result.entries.map { it.id })
        assertEquals("list", result.diagnostics.response)
        assertEquals(1, result.diagnostics.disabledCount)
        assertEquals(1, result.diagnostics.otherPackageCount)
        assertEquals(1, result.diagnostics.invalidCount)
        assertEquals(1, result.diagnostics.duplicateCount)
        assertNull(result.diagnostics.failureStage)
    }

    @Test fun cacheHitsRecheckPermissionAndRevocationNeverReturnsCachedRows() {
        DiagnosticShortcutLauncherShadow.rows = listOf(shortcut("scan"))
        val fresh = snapshot()
        assertFalse(fresh.diagnostics.cacheHit)
        val beforeHitChecks = DiagnosticShortcutLauncherShadow.permissionChecks
        val hit = snapshot()
        assertTrue(hit.diagnostics.cacheHit)
        assertEquals("granted", hit.diagnostics.hostPermission)
        assertEquals("list", hit.diagnostics.response)
        assertEquals(beforeHitChecks + 1, DiagnosticShortcutLauncherShadow.permissionChecks)
        assertEquals(1, DiagnosticShortcutLauncherShadow.requests.size)
        DiagnosticShortcutLauncherShadow.allowed = false
        val revoked = snapshot()
        assertTrue(revoked.entries.isEmpty())
        assertEquals("denied", revoked.diagnostics.hostPermission)
        assertEquals("not_queried", revoked.diagnostics.response)
        assertFalse(revoked.diagnostics.cacheHit)
        assertEquals(1, DiagnosticShortcutLauncherShadow.requests.size)
    }

    @Test fun revocationDuringQueryPreservesEvidenceButWithholdsTheRows() {
        DiagnosticShortcutLauncherShadow.rows = listOf(shortcut("scan"))
        DiagnosticShortcutLauncherShadow.onQuery = { DiagnosticShortcutLauncherShadow.allowed = false }
        val result = snapshot()
        assertEquals("host_permission_required", result.status)
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.returnedCount)
        assertEquals(0, result.usableCount)
        assertEquals("list", result.diagnostics.response)
        assertEquals("denied", result.diagnostics.hostPermission)
        assertEquals("permission_after_query", result.diagnostics.failureStage)
    }

    @Test fun successfulFallbackDescribesOnlyTheFinalBasicQuery() {
        DiagnosticShortcutLauncherShadow.rejectExtended = true
        DiagnosticShortcutLauncherShadow.rows = listOf(shortcut("scan"), shortcut("disabled", disabled = true))
        val result = snapshot()
        assertEquals("available", result.status)
        assertEquals(DiagnosticShortcutLauncherShadow.BASE, result.queryFlags)
        assertEquals(2, result.returnedCount)
        assertEquals(1, result.usableCount)
        assertEquals(1, result.diagnostics.disabledCount)
        assertEquals("list", result.diagnostics.response)
        assertNull(result.diagnostics.failureStage)
        assertNotNull(result.fallbackReason)
        assertEquals(2, DiagnosticShortcutLauncherShadow.requests.size)
        NativeShortcutSearch.invalidate()
        DiagnosticShortcutLauncherShadow.rows = null
        val noResponse = snapshot()
        assertEquals("null", noResponse.diagnostics.response)
        assertEquals(0, noResponse.returnedCount)
        assertEquals(0, noResponse.diagnostics.disabledCount)
        assertNull(noResponse.diagnostics.failureStage)
    }

    @Test fun fallbackFailureIsNotReportedAsASuccessfulEmptyRead() {
        DiagnosticShortcutLauncherShadow.rejectExtended = true
        DiagnosticShortcutLauncherShadow.queryFailure = IllegalStateException("private fixture message")
        val result = snapshot()
        assertEquals("service_unavailable", result.status)
        assertEquals("not_queried", result.diagnostics.response)
        assertEquals("fallback_query", result.diagnostics.failureStage)
        assertEquals("granted", result.diagnostics.hostPermission)
        assertEquals(DiagnosticShortcutLauncherShadow.BASE, result.queryFlags)
        assertFalse(result.toString().contains("private fixture message"))
        assertEquals(2, DiagnosticShortcutLauncherShadow.requests.size)
    }

    @Test fun permissionCheckFailureIsUnknownAndDoesNotQuery() {
        DiagnosticShortcutLauncherShadow.permissionFailure = IllegalStateException("private permission message")
        val result = snapshot()
        assertEquals("service_unavailable", result.status)
        assertEquals("unknown", result.diagnostics.hostPermission)
        assertEquals("not_queried", result.diagnostics.response)
        assertEquals("permission_before_query", result.diagnostics.failureStage)
        assertFalse(result.toString().contains("private permission message"))
        assertTrue(DiagnosticShortcutLauncherShadow.requests.isEmpty())
    }

    @Test fun failedFallbackPermissionRecheckDoesNotReuseTheEarlierGrant() {
        DiagnosticShortcutLauncherShadow.rejectExtended = true
        DiagnosticShortcutLauncherShadow.permissionFailureAt = 2
        DiagnosticShortcutLauncherShadow.permissionFailure = IllegalStateException("private recheck message")
        val result = snapshot()
        assertEquals("service_unavailable", result.status)
        assertEquals("unknown", result.diagnostics.hostPermission)
        assertEquals("not_queried", result.diagnostics.response)
        assertEquals("fallback_permission", result.diagnostics.failureStage)
        assertEquals(1, DiagnosticShortcutLauncherShadow.requests.size)
    }

    @Test fun cancellationDuringPlatformReadStillPropagates() {
        val cancellation = CancellationSignal()
        DiagnosticShortcutLauncherShadow.onQuery = { cancellation.cancel() }
        assertThrows(OperationCanceledException::class.java) {
            NativeShortcutSearch.snapshotForPackage(app, owner, cancellation)
        }
    }
}

@Implements(LauncherApps::class)
class DiagnosticShortcutLauncherShadow : ShadowLauncherApps() {
    @Implementation override fun hasShortcutHostPermission(): Boolean {
        permissionChecks++
        if (permissionChecks >= permissionFailureAt) permissionFailure?.let { throw it }
        return allowed
    }

    @Implementation override fun getShortcuts(query: LauncherApps.ShortcutQuery, user: UserHandle): MutableList<ShortcutInfo>? {
        val owner = ReflectionHelpers.getField<String?>(query, "mPackage")
        val flags = ReflectionHelpers.getField<Int>(query, "mQueryFlags")
        requests += owner to flags
        if (rejectExtended && flags != BASE) throw SecurityException("private extended query message")
        queryFailure?.let { throw it }
        onQuery?.invoke()
        return rows?.toMutableList()
    }

    companion object {
        const val BASE = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        var rows: List<ShortcutInfo>? = emptyList()
        var allowed = true
        var permissionChecks = 0
        var rejectExtended = false
        var permissionFailure: RuntimeException? = null
        var permissionFailureAt = 1
        var queryFailure: RuntimeException? = null
        var onQuery: (() -> Unit)? = null
        val requests = mutableListOf<Pair<String?, Int>>()
        @JvmStatic @Resetter fun resetFixture() {
            rows = emptyList(); allowed = true; permissionChecks = 0; rejectExtended = false
            permissionFailure = null; permissionFailureAt = 1; queryFailure = null; onQuery = null; requests.clear()
        }
    }
}
