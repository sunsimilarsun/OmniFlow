package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowApplicationPackageManager

/** Synthetic PM evidence and handoff results; no external map app or destination is exercised. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [AppSearchAvailabilityPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAppSearchAvailabilityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.maps"
    private val adapter = SearchAppAdapterRegistry.Adapter("example-map-search", "地图搜索", owner,
        "https://maps.example.org/search?q={query}", "user_supplied", "")

    @Before fun reset() {
        AppSearchAvailabilityPackageManagerShadow.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun info(packageName: String = owner, enabled: Boolean = true, appEnabled: Boolean = true,
                     exported: Boolean = true, permission: String? = null) = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            this.packageName = packageName; name = "$packageName.Search"
            this.enabled = enabled; this.exported = exported; this.permission = permission
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName; this.enabled = appEnabled
            }
        }
    }

    private fun responses(rows: List<ResolveInfo> = emptyList(), application: ApplicationInfo? = null) {
        AppSearchAvailabilityPackageManagerShadow.intercept = true
        AppSearchAvailabilityPackageManagerShadow.owner = owner
        AppSearchAvailabilityPackageManagerShadow.rows = rows
        AppSearchAvailabilityPackageManagerShadow.response = rows.firstOrNull()
        AppSearchAvailabilityPackageManagerShadow.application = application
    }

    private fun route(packageName: String = owner): NativeRouteStore.Resolved {
        val rule = NativeRouteStore.Rule("example-search", "地图搜索", "map", adapter.urlTemplate,
            "specifiedApp", "app_search", packageName, entryType = "public_deeplink")
        return NativeRouteStore.resolve("中文 + & 50% 🎵", rule, listOf(rule), false)
    }

    private fun withActivity(block: (AppSearchAvailabilityActivity) -> Unit) {
        val controller = Robolectric.buildActivity(AppSearchAvailabilityActivity::class.java).setup()
        try { block(controller.get()) } finally {
            AppSearchAvailabilityPackageManagerShadow.resetState()
            controller.pause().stop().destroy()
        }
    }

    private fun execute(activity: AppSearchAvailabilityActivity, target: NativeRouteStore.Resolved = route()) =
        NativeRouteDispatch.execute(activity, target) { fail("must not switch to an internal browser") }

    private fun assertBound(intent: Intent) {
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(owner, intent.`package`)
        assertNull(intent.component)
        assertEquals("中文 + & 50% 🎵", intent.data!!.getQueryParameter("q"))
        assertEquals(setOf("q"), intent.data!!.queryParameterNames)
    }

    @Test fun evoMarketSearchRoundTripsIntoQueryDockAndDispatchesExactlyOneBoundKeyword() = withActivity { activity ->
        val pkg = "com.xiaomi.market"
        val row = JSONObject().put("name", "应用商店").put("pkgName", pkg).put("url", "market://search?q=%s")
        val root = JSONObject().put("version", 3).put("search", JSONArray().put(row))
        val rule = requireNotNull(SearchAdvancedActionImport.preview(root.toString(), emptyList()).rows.single().rule)
        assertFalse(rule.enabled)
        val saved = NativeRouteStore.decode(NativeRouteStore.encode(listOf(rule.copy(enabled = true)))).single()
        assertEquals("public_deeplink", saved.entryType)
        assertEquals(SearchProductPolicy.APP_SEARCH, SearchProductPolicy.kind(saved.actionType, saved.entryType))
        assertFalse(NativeLocalSearch.isConfiguredShortcut(saved))
        assertTrue(saved.dockVisible)
        val query = "中文 + & 50%# 🎵"
        responses()
        execute(activity, NativeRouteStore.resolve(query, saved, listOf(saved), false))
        val target = activity.attempts.single()
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(pkg, target.`package`)
        assertEquals("market", target.data!!.scheme)
        assertEquals("search", target.data!!.host)
        assertEquals(setOf("q"), target.data!!.queryParameterNames)
        assertEquals(query, target.data!!.getQueryParameter("q"))
        assertNull(target.data!!.fragment)
    }

    @Test fun evoSearchPageWithoutKeywordContractOpensOnlyItsOriginalComponent() = withActivity { activity ->
        val row = JSONObject().put("name", "应用搜索").put("pkgName", owner).put("targetClass", ".Search")
            .put("externUrl", "example://open")
        val root = JSONObject().put("version", 3).put("search", JSONArray().put(row))
        val imported = SearchAdvancedActionImport.preview(root.toString(), emptyList()).rows.single()
        assertTrue(imported.notes.any { "externUrl" in it })
        val rule = requireNotNull(imported.rule).copy(enabled = true)
        assertTrue(rule.manualSearchPage)
        assertFalse(rule.acceptsQuery)
        assertFalse(rule.dockVisible)
        assertEquals(SearchProductPolicy.APP_SEARCH, SearchProductPolicy.kind(rule.actionType, rule.entryType))
        val resolved = NativeRouteStore.resolve("我的关键词", rule, listOf(rule), false)
        assertEquals("", resolved.query)
        execute(activity, resolved)
        val target = activity.attempts.single()
        assertEquals(Intent.ACTION_MAIN, target.action)
        assertEquals(owner, target.component!!.packageName)
        assertEquals("$owner.Search", target.component!!.className)
        assertNull(target.data)
        assertNull(target.extras)
    }

    @Test fun evoUriWithAComponentKeepsBothThePageAndTheKeyword() = withActivity { activity ->
        val row = JSONObject().put("name", "搜索").put("pkgName", owner).put("targetClass", ".Search")
            .put("url", "sample://search?term=%q")
        val root = JSONObject().put("version", 3).put("search", JSONArray().put(row))
        val rule = requireNotNull(SearchAdvancedActionImport.preview(root.toString(), emptyList()).rows.single().rule)
            .copy(enabled = true)
        val resolved = NativeRouteStore.resolve("中 & 文", rule, listOf(rule), false)
        responses(listOf(info()))
        execute(activity, resolved)
        val intent = activity.attempts.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(owner, intent.component!!.packageName)
        assertEquals("$owner.Search", intent.component!!.className)
        assertEquals("中 & 文", intent.data!!.getQueryParameter("term"))
        responses()
        assertThrows(IllegalArgumentException::class.java) { execute(activity, resolved) }
        assertEquals(1, activity.attempts.size)
    }

    @Test fun invisibleHandlerRemainsTestableAndDispatchesOnceToTheOriginalPackage() = withActivity { activity ->
        responses()
        val probe = SearchAppAdapterRegistry.probe(app, adapter)
        assertEquals(SearchAppAdapterRegistry.State.NOT_VISIBLE_OR_MISSING, probe.state)
        assertTrue(probe.testable)
        assertFalse(probe.handlerFound)
        assertTrue(activity.attempts.isEmpty())
        execute(activity)
        assertEquals(1, activity.attempts.size)
        assertBound(activity.attempts.single())
    }

    @Test fun disabledApplicationOverridesFilteredHandlersAndQueryFailure() {
        responses(application = info(appEnabled = false).activityInfo.applicationInfo)
        AppSearchAvailabilityPackageManagerShadow.queryFailure = SecurityException("fixture unavailable")
        val probe = SearchAppAdapterRegistry.probe(app, adapter)
        assertEquals(SearchAppAdapterRegistry.State.DISABLED, probe.state)
        assertFalse(probe.testable)
        assertFalse(probe.handlerFound)
    }

    @Test fun disabledKnownHandlersAreNotTestableOrDispatched() = withActivity { activity ->
        for (disabled in listOf(info(enabled = false), info(appEnabled = false))) {
            responses(listOf(disabled))
            val probe = SearchAppAdapterRegistry.probe(app, adapter)
            assertEquals(SearchAppAdapterRegistry.State.DISABLED, probe.state)
            assertFalse(probe.testable)
            assertThrows(IllegalArgumentException::class.java) { execute(activity) }
            assertTrue(activity.attempts.isEmpty())
        }
        assertNotEquals(0, AppSearchAvailabilityPackageManagerShadow.queryFlags and PackageManager.MATCH_DISABLED_COMPONENTS)
    }

    @Test fun permissionRestrictionBlocksTrialAndDispatchUntilTheRealPermissionIsGranted() = withActivity { activity ->
        responses(listOf(info(permission = Manifest.permission.READ_CONTACTS)))
        val restricted = SearchAppAdapterRegistry.probe(app, adapter)
        assertEquals(SearchAppAdapterRegistry.State.RESTRICTED, restricted.state)
        assertFalse(restricted.testable)
        assertThrows(IllegalArgumentException::class.java) { execute(activity) }
        assertTrue(activity.attempts.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        val granted = SearchAppAdapterRegistry.probe(app, adapter)
        assertTrue(granted.handlerFound)
        assertTrue(granted.testable)
        execute(activity)
        assertEquals(1, activity.attempts.size)
        assertBound(activity.attempts.single())
    }

    @Test fun unexportedHandlerIsRestrictedAndNeverDispatched() = withActivity { activity ->
        responses(listOf(info(exported = false)))
        assertEquals(SearchAppAdapterRegistry.State.RESTRICTED, SearchAppAdapterRegistry.probe(app, adapter).state)
        assertFalse(SearchAppAdapterRegistry.probe(app, adapter).testable)
        assertThrows(IllegalArgumentException::class.java) { execute(activity) }
        assertTrue(activity.attempts.isEmpty())
    }

    @Test fun anAccessibleHandlerWinsOverDisabledAlternativesWithoutClaimingACompletedSearch() {
        responses(listOf(info(enabled = false), info()))
        val probe = SearchAppAdapterRegistry.probe(app, adapter)
        assertTrue(probe.handlerFound)
        assertTrue(probe.testable)
        assertTrue(probe.explanation.contains("尚未验证"))
    }

    @Test fun visibleAppWithoutHandlerAndQueryFailureRemainUncertainAndTestable() {
        responses(application = info().activityInfo.applicationInfo)
        assertEquals(SearchAppAdapterRegistry.State.NO_PUBLIC_HANDLER, SearchAppAdapterRegistry.probe(app, adapter).state)
        assertTrue(SearchAppAdapterRegistry.probe(app, adapter).testable)
        AppSearchAvailabilityPackageManagerShadow.queryFailure = IllegalStateException("fixture query failure")
        val failed = SearchAppAdapterRegistry.probe(app, adapter)
        assertEquals(SearchAppAdapterRegistry.State.QUERY_FAILED, failed.state)
        assertTrue(failed.testable)
        assertFalse(failed.handlerFound)
    }

    @Test fun wrongPackageAndSelfTargetsAreRejectedBeforeAnyLaunch() = withActivity { activity ->
        responses(listOf(info(packageName = "org.example.browser")))
        assertThrows(IllegalArgumentException::class.java) { execute(activity) }
        for (response in listOf(null, info(packageName = app.packageName))) {
            AppSearchAvailabilityPackageManagerShadow.response = response
            assertThrows(IllegalArgumentException::class.java) { execute(activity, route(app.packageName)) }
        }
        assertEquals(SearchAppAdapterRegistry.State.RESTRICTED,
            SearchAppAdapterRegistry.probe(app, adapter.copy(packageName = app.packageName)).state)
        assertTrue(activity.attempts.isEmpty())
    }

    @Test fun failedNullableResolverHandoffNeverRemovesThePackageOrRetriesInABrowser() = withActivity { activity ->
        responses()
        for (failure in listOf(ActivityNotFoundException("fixture missing"), SecurityException("fixture denied"))) {
            activity.attempts.clear(); activity.handoffFailure = failure
            assertSame(failure, assertThrows(RuntimeException::class.java) { execute(activity) })
            assertEquals(1, activity.attempts.size)
            assertBound(activity.attempts.single())
        }
    }
}

class AppSearchAvailabilityActivity : Activity() {
    val attempts = mutableListOf<Intent>()
    var handoffFailure: RuntimeException? = null
    override fun startActivity(intent: Intent) {
        attempts += Intent(intent)
        handoffFailure?.let { throw it }
    }
}

/** Includes disabled and restricted metadata which the ordinary PM shadow would filter away. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class AppSearchAvailabilityPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? =
        if (intercept) response else super.resolveActivity(intent, flags)

    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (!intercept) return super.queryIntentActivities(intent, flags)
        queryFlags = flags
        queryFailure?.let { throw it }
        return rows.toMutableList()
    }

    @Implementation override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo {
        if (!intercept || packageName != owner) return super.getApplicationInfo(packageName, flags)
        return application ?: throw PackageManager.NameNotFoundException(packageName)
    }

    companion object {
        var intercept = false
        var owner = ""
        var response: ResolveInfo? = null
        var rows = emptyList<ResolveInfo>()
        var application: ApplicationInfo? = null
        var queryFailure: RuntimeException? = null
        var queryFlags = 0
        @JvmStatic @Resetter fun resetState() {
            intercept = false; owner = ""; response = null; rows = emptyList()
            application = null; queryFailure = null; queryFlags = 0
        }
    }
}
