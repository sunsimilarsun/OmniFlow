package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.SearchManager
import android.app.SearchableInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.util.ReflectionHelpers

/** Real discovery code with bounded public framework metadata; no target app is launched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [StandardSearchPackageManagerShadow::class, StandardSearchManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAppSearchSnapshotTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.search"

    @Before fun reset() {
        StandardSearchPackageManagerShadow.resetState()
        StandardSearchManagerShadow.resetState()
        NativeAppSearchDiscovery.invalidate()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun activity(name: String = "Search", packageName: String = owner,
                         exported: Boolean = true, permission: String? = null): ComponentName {
        val component = ComponentName(packageName, "$packageName.$name")
        val info = ActivityInfo().apply {
            this.packageName = packageName; this.name = component.className
            this.exported = exported; enabled = true; this.permission = permission
            nonLocalizedLabel = "示例$name"
            applicationInfo = ApplicationInfo().apply { this.packageName = packageName; enabled = true }
        }
        StandardSearchPackageManagerShadow.activities[component] = info
        return component
    }

    private fun searchable(target: ComponentName): SearchableInfo =
        ReflectionHelpers.newInstance(SearchableInfo::class.java).also {
            ReflectionHelpers.setField(it, "mSearchActivity", target)
        }

    private fun actionSearch(vararg components: ComponentName) {
        StandardSearchPackageManagerShadow.rows = components.map { component -> ResolveInfo().apply {
            activityInfo = StandardSearchPackageManagerShadow.activities.getValue(component)
        } }
    }

    private fun standardRoute(component: ComponentName): NativeRouteStore.Resolved {
        val rule = NativeRouteStore.Rule("standard-search", "标准搜索", "", "", "specifiedApp",
            "app_search", component.packageName, component.className, entryType = "public_activity",
            intentAction = Intent.ACTION_SEARCH)
        return NativeRouteStore.resolve("咖啡 A+B & 50%", rule, listOf(rule), false)
    }

    private fun withDispatchActivity(block: (StandardSearchDispatchActivity) -> Unit) {
        val controller = Robolectric.buildActivity(StandardSearchDispatchActivity::class.java).setup()
        try { block(controller.get()) } finally { controller.pause().stop().destroy() }
    }

    @Test fun snapshotsReusePublicDiscoveryUntilExplicitInvalidation() {
        actionSearch(activity())
        val first = NativeAppSearchDiscovery.snapshot(app)
        repeat(5) { assertSame(first, NativeAppSearchDiscovery.snapshot(app)) }
        assertEquals(1, first.endpoints.size)
        assertFalse(first.partial)
        assertFalse(first.truncated)
        assertEquals(1, StandardSearchPackageManagerShadow.queries.size)
        assertEquals(Intent.ACTION_SEARCH, StandardSearchPackageManagerShadow.queries.single().action)
        assertNull(StandardSearchPackageManagerShadow.queries.single().extras)
        NativeAppSearchDiscovery.invalidate()
        StandardSearchPackageManagerShadow.rows = emptyList()
        assertTrue(NativeAppSearchDiscovery.snapshot(app).endpoints.isEmpty())
        assertEquals(2, StandardSearchPackageManagerShadow.queries.size)
    }

    @Test fun inputWorkIsBoundedBeforeEndpointOutputIsTruncated() {
        val components = (0 until 400).map { activity("Search$it") }
        actionSearch(*components.toTypedArray())
        val scan = NativeAppSearchDiscovery.discover(app)
        assertEquals(120, scan.endpoints.size)
        assertTrue(scan.truncated)
        assertFalse(scan.partial)
        assertEquals(256, StandardSearchPackageManagerShadow.metadataReads)
        assertEquals(1, StandardSearchPackageManagerShadow.queries.size)
    }

    @Test fun samePackageSearchableDeclarationBindsTheRealReceiverAndCrossPackageDeclarationIsRejected() {
        val proxy = activity("Proxy")
        val actual = activity("Actual")
        actionSearch(proxy)
        StandardSearchManagerShadow.targets[proxy] = searchable(actual)
        val bound = NativeAppSearchDiscovery.discover(app)
        assertEquals(actual.className, bound.endpoints.single().className)
        assertEquals(NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO, bound.endpoints.single().evidence)
        val other = activity("Other", "org.example.other")
        StandardSearchManagerShadow.targets[proxy] = searchable(other)
        val rejected = NativeAppSearchDiscovery.discover(app)
        assertTrue(rejected.endpoints.isEmpty())
        assertTrue(rejected.partial)
    }

    @Test fun partialProtocolFailureKeepsAvailableGlobalMetadataAndReportsTheFailure() {
        val public = activity()
        StandardSearchManagerShadow.global = listOf(searchable(public))
        StandardSearchPackageManagerShadow.queryFailure = SecurityException("fixture query denied")
        val result = NativeAppSearchDiscovery.snapshot(app)
        assertEquals(public.className, result.endpoints.single().className)
        assertTrue(result.partial)
        assertFalse(result.truncated)
        assertSame(result, NativeAppSearchDiscovery.snapshot(app))
    }

    @Test fun cancellationDuringMetadataReadStopsTheScanAndNeverCachesAPartialSuccess() {
        actionSearch(activity("One"), activity("Two"))
        val cancellation = CancellationSignal()
        StandardSearchPackageManagerShadow.afterMetadataRead = { cancellation.cancel() }
        assertThrows(OperationCanceledException::class.java) { NativeAppSearchDiscovery.snapshot(app, cancellation) }
        assertEquals(1, StandardSearchPackageManagerShadow.metadataReads)
        StandardSearchPackageManagerShadow.afterMetadataRead = null
        val fresh = NativeAppSearchDiscovery.snapshot(app)
        assertEquals(2, fresh.endpoints.size)
        assertFalse(fresh.partial)
        assertEquals(2, StandardSearchPackageManagerShadow.queries.size)
        assertThrows(OperationCanceledException::class.java) { NativeAppSearchDiscovery.snapshot(app, cancellation) }
    }

    @Test fun protectedUnexportedAndSelfActivitiesNeverBecomeSearchEndpoints() {
        actionSearch(activity("Protected", permission = Manifest.permission.READ_CONTACTS),
            activity("Private", exported = false), activity("Self", app.packageName), activity("Public"))
        val scan = NativeAppSearchDiscovery.discover(app)
        assertEquals("$owner.Public", scan.endpoints.single().className)
        assertFalse(scan.partial)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertEquals(2, NativeAppSearchDiscovery.discover(app).endpoints.size)
    }

    @Test fun declarationRemovedAfterBackgroundValidationBlocksStandardDispatchEvenIfActivityRemainsPublic() =
        withDispatchActivity { host ->
            val component = activity()
            actionSearch(component)
            assertTrue(NativeAppSearchDiscovery.isAvailable(app, component.packageName, component.className))
            actionSearch() // Simulate an update removing the declaration, not the exported Activity.
            assertTrue(app.packageManager.getActivityInfo(component, 0).exported)
            val failure = assertThrows(IllegalArgumentException::class.java) {
                NativeRouteDispatch.executeInSession(host, standardRoute(component), { true }) {
                    fail("standard search must not fall back to a browser")
                }
            }
            assertTrue(failure.message.orEmpty().contains("撤销"))
            assertTrue(host.attempts.isEmpty())
        }

    @Test fun privacyRevisionChangingDuringFinalBinderReadsStopsTheActualStartActivity() =
        withDispatchActivity { host ->
            val component = activity()
            actionSearch(component)
            assertTrue(NativeAppSearchDiscovery.isAvailable(app, component.packageName, component.className))
            var current = true
            StandardSearchPackageManagerShadow.afterMetadataRead = { current = false }
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteDispatch.executeInSession(host, standardRoute(component), { current }) {
                    fail("standard search must not fall back to a browser")
                }
            }
            assertFalse(current)
            assertTrue(host.attempts.isEmpty())
            StandardSearchPackageManagerShadow.afterMetadataRead = null
            current = true
            NativeRouteDispatch.executeInSession(host, standardRoute(component), { current }) { fail("unexpected browser") }
            val sent = host.attempts.single()
            assertEquals(component, sent.component)
            assertEquals("咖啡 A+B & 50%", sent.getStringExtra(SearchManager.QUERY))
            assertEquals(sent.getStringExtra(SearchManager.QUERY), sent.getStringExtra(SearchManager.USER_QUERY))
        }

    @Test fun existingManualPublicActivityContractDoesNotAcquireAStandardDiscoveryRequirement() =
        withDispatchActivity { host ->
            val component = activity()
            actionSearch()
            NativeRouteDispatch.execute(host, standardRoute(component)) { fail("unexpected browser") }
            assertEquals(component, host.attempts.single().component)
        }
}

class StandardSearchDispatchActivity : Activity() {
    val attempts = mutableListOf<Intent>()
    override fun startActivity(intent: Intent) { attempts += Intent(intent) }
}

@Implements(SearchManager::class)
class StandardSearchManagerShadow {
    @Implementation fun getSearchablesInGlobalSearch(): List<SearchableInfo> = global
    @Implementation fun getSearchableInfo(component: ComponentName): SearchableInfo? = targets[component]
    companion object {
        var global = emptyList<SearchableInfo>()
        val targets = mutableMapOf<ComponentName, SearchableInfo>()
        @JvmStatic @Resetter fun resetState() { global = emptyList(); targets.clear() }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class StandardSearchPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action != Intent.ACTION_SEARCH) return super.queryIntentActivities(intent, flags)
        queries += Intent(intent)
        queryFailure?.let { throw it }
        return rows.toMutableList()
    }
    @Implementation override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo {
        val value = activities[component] ?: return super.getActivityInfo(component, flags)
        metadataReads++
        afterMetadataRead?.invoke()
        return value
    }
    companion object {
        var rows = emptyList<ResolveInfo>()
        val activities = mutableMapOf<ComponentName, ActivityInfo>()
        val queries = mutableListOf<Intent>()
        var queryFailure: RuntimeException? = null
        var metadataReads = 0
        var afterMetadataRead: (() -> Unit)? = null
        @JvmStatic @Resetter fun resetState() {
            rows = emptyList(); activities.clear(); queries.clear(); queryFailure = null
            metadataReads = 0; afterMetadataRead = null
        }
    }
}
