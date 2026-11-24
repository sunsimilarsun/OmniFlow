package dev.omniflow.omniflow

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Synthetic packages exercise availability presentation, not the real Alipay application. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchCommonFunctionCatalogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val entry get() = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }

    private fun install(enabled: Boolean): ApplicationInfo {
        val info = ApplicationInfo().apply { packageName = entry.packageName; this.enabled = enabled }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = requireNotNull(entry.packageName); applicationInfo = info
        })
        return info
    }

    @Test fun absenceAndVisibilityWithoutHandlerRemainUnverifiedButTrialable() {
        val absent = SearchEntryCatalog.probeFunction(app, entry)
        assertEquals(SearchEntryCatalog.FunctionState.NOT_VISIBLE_OR_MISSING, absent.state)
        assertFalse(absent.detected)
        assertTrue(absent.testable)
        install(true)
        val visible = SearchEntryCatalog.probeFunction(app, entry)
        assertEquals(SearchEntryCatalog.FunctionState.APP_VISIBLE, visible.state)
        assertFalse(visible.detected)
        assertTrue(visible.testable)
    }

    @Test fun explicitlyDisabledApplicationIsNotOfferedAsATrial() {
        install(false)
        val probe = SearchEntryCatalog.probeFunction(app, entry)
        assertEquals(SearchEntryCatalog.FunctionState.DISABLED, probe.state)
        assertFalse(probe.testable)
        assertFalse(probe.detected)
    }

    @Suppress("DEPRECATION")
    @Test fun publicHandlerEvidenceDoesNotClaimTheDestinationWasVerified() {
        val owner = install(true)
        val request = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(entry.urlTemplate))
            .addCategory(Intent.CATEGORY_DEFAULT).setPackage(entry.packageName)
        shadowOf(app.packageManager).addResolveInfoForIntent(request, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = entry.packageName; name = "fixture.ScanActivity"
                applicationInfo = owner; exported = true; enabled = true
            }
        })
        val probe = SearchEntryCatalog.probeFunction(app, entry)
        assertEquals(SearchEntryCatalog.FunctionState.HANDLER_FOUND, probe.state)
        assertTrue(probe.detected)
        assertTrue(probe.testable)
        assertTrue(probe.explanation.contains("仍需试运行"))
        assertTrue(NativeRouteStore.loadAll(app).none { SearchEntryCatalog.alreadyAdded(entry, listOf(it)) })
    }
}
