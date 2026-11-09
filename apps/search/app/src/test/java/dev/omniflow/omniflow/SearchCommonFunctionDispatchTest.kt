package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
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

/** The platform response is controlled independently from dispatch acceptance. No Alipay or
 * Amap app is installed; these checks cannot establish that a real destination screen works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [CommonFunctionPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchCommonFunctionDispatchTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun resetPlatformResponses() {
        CommonFunctionPackageManagerShadow.resetCommonFunctionState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun functionRule(uri: String = "alipays://platformapi/startapp?saId=10000007") =
        NativeRouteStore.Rule("alipay-scan-fixture", "支付宝扫一扫", "", uri,
            "specifiedApp", "deepLink", "com.eg.android.AlipayGphone", showInDock = false)

    private fun route(rule: NativeRouteStore.Rule, keyword: String = "") =
        NativeRouteStore.resolve(keyword, rule, listOf(rule), honorAlias = false)

    private fun resolvedInfo(owner: String = "com.eg.android.AlipayGphone", exported: Boolean = true,
                             enabled: Boolean = true, appEnabled: Boolean = true,
                             permission: String? = null) = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            packageName = owner
            name = "$owner.PublicEntry"
            this.exported = exported
            this.enabled = enabled
            this.permission = permission
            applicationInfo = ApplicationInfo().apply {
                packageName = owner
                this.enabled = appEnabled
            }
        }
    }

    private fun withActivity(block: (CommonFunctionDispatchActivity) -> Unit) {
        val controller = Robolectric.buildActivity(CommonFunctionDispatchActivity::class.java).setup()
        try { block(controller.get()) }
        finally {
            CommonFunctionPackageManagerShadow.resetCommonFunctionState()
            controller.pause().stop().destroy()
        }
    }

    private fun respondWith(activity: Activity, route: NativeRouteStore.Resolved, response: ResolveInfo?) {
        CommonFunctionPackageManagerShadow.response = response
        CommonFunctionPackageManagerShadow.intercept = true
        val query = Intent(Intent.ACTION_VIEW, Uri.parse(route.url)).setPackage(route.rule.packageName)
        // Establish the exact premise, including synthetic non-exported/disabled resolver metadata.
        assertSame(response, activity.packageManager.resolveActivity(query, 0))
        CommonFunctionPackageManagerShadow.queries.clear()
    }

    private fun execute(activity: CommonFunctionDispatchActivity, route: NativeRouteStore.Resolved) {
        NativeRouteDispatch.execute(activity, route) { fail("must not enter the internal browser") }
    }

    private fun assertBoundView(intent: Intent, owner: String, uri: String) {
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(owner, intent.`package`)
        assertNull("a package URI must not acquire a guessed component", intent.component)
        assertEquals(uri, intent.dataString)
        assertFalse(intent.hasExtra(android.app.SearchManager.QUERY))
        assertNotEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test fun filteredResolverStillDispatchesOnlyTheUnchangedPackageBoundFunctionWithoutAKeyword() = withActivity { activity ->
        val rule = functionRule()
        val target = route(rule)
        assertFalse(rule.acceptsQuery)
        assertFalse(rule.needsShortcutInput)
        respondWith(activity, target, null)

        execute(activity, target)

        assertEquals(1, activity.attempts.size)
        assertBoundView(activity.attempts.single(), rule.packageName!!, rule.urlTemplate)
        assertEquals(1, CommonFunctionPackageManagerShadow.queries.size)
        assertEquals(rule.packageName, CommonFunctionPackageManagerShadow.queries.single().`package`)
    }

    @Test fun acceptedPublicFunctionKeepsItsFixedUriEvenWhenOpenedFromTypedSearch() = withActivity { activity ->
        val rule = functionRule("alipayqr://platformapi/startapp?saId=20000056")
        val target = route(rule, "支付宝 付款码 & 咖啡")
        respondWith(activity, target, resolvedInfo())

        execute(activity, target)

        assertEquals(1, activity.attempts.size)
        assertBoundView(activity.attempts.single(), rule.packageName!!, rule.urlTemplate)
    }

    private fun rejects(info: ResolveInfo) = withActivity { activity ->
        val target = route(functionRule())
        respondWith(activity, target, info)
        assertThrows(IllegalArgumentException::class.java) { execute(activity, target) }
        assertTrue("an explicitly invalid handler must never be dispatched", activity.attempts.isEmpty())
    }

    @Test fun wrongPackageResolutionIsRejectedWithoutAnImplicitRetry() = rejects(resolvedInfo(owner = "example.browser"))
    @Test fun nonExportedResolutionIsRejectedBeforeDispatch() = rejects(resolvedInfo(exported = false))
    @Test fun disabledActivityResolutionIsRejectedBeforeDispatch() = rejects(resolvedInfo(enabled = false))
    @Test fun disabledApplicationResolutionIsRejectedBeforeDispatch() = rejects(resolvedInfo(appEnabled = false))
    @Test fun permissionProtectedResolutionIsRejectedWithoutThatPermission() =
        rejects(resolvedInfo(permission = Manifest.permission.READ_CONTACTS))

    @Test fun filteredResolverDoesNotPermitAnUnresolvedExplicitComponentOrSelfTarget() = withActivity { activity ->
        val base = functionRule()
        for (rule in listOf(base.copy(targetClass = "com.eg.android.AlipayGphone.PrivateActivity"),
            base.copy(packageName = app.packageName))) {
            val target = route(rule)
            respondWith(activity, target, null)
            assertThrows(IllegalArgumentException::class.java) { execute(activity, target) }
        }
        assertTrue(activity.attempts.isEmpty())
    }

    @Test fun aRejectedFunctionHandoffIsPropagatedWithoutChangingItsPackageOrOpeningABrowser() = withActivity { activity ->
        val rule = functionRule()
        val target = route(rule)
        respondWith(activity, target, null)
        for (failure in listOf(ActivityNotFoundException("fixture absent"), SecurityException("fixture blocked"))) {
            activity.attempts.clear()
            activity.handoffFailure = failure
            assertSame(failure, assertThrows(RuntimeException::class.java) { execute(activity, target) })
            assertEquals("no fallback or second launch after failure", 1, activity.attempts.size)
            assertBoundView(activity.attempts.single(), rule.packageName!!, rule.urlTemplate)
        }
    }

    @Test fun amapSearchEncodesTheWholeKeywordAndNeverFallsBackToAnUnboundBrowser() = withActivity { activity ->
        val template = "androidamap://poi?sourceApplication=OmniFlow&keywords={query}&dev=0"
        val rule = NativeRouteStore.Rule("amap-fixture", "高德地点搜索", "", template,
            "specifiedApp", "app_search", "com.autonavi.minimap", entryType = "public_deeplink")
        val keyword = "咖啡 & 茶"
        val target = route(rule, keyword)
        val expected = "androidamap://poi?sourceApplication=OmniFlow&keywords=%E5%92%96%E5%95%A1%20%26%20%E8%8C%B6&dev=0"
        assertEquals(expected, target.url)
        respondWith(activity, target, null)

        execute(activity, target)

        assertEquals(1, activity.attempts.size)
        assertBoundView(activity.attempts.single(), rule.packageName!!, expected)
        assertEquals(keyword, activity.attempts.single().data!!.getQueryParameter("keywords"))
        assertEquals(setOf("sourceApplication", "keywords", "dev"), activity.attempts.single().data!!.queryParameterNames)

        activity.attempts.clear()
        val failure = ActivityNotFoundException("fixture Amap absent")
        activity.handoffFailure = failure
        assertSame(failure, assertThrows(ActivityNotFoundException::class.java) { execute(activity, target) })
        assertEquals("failed app search must not retry with a browser Intent", 1, activity.attempts.size)
        assertBoundView(activity.attempts.single(), rule.packageName!!, expected)
    }
}

/** Controlled platform handoff boundary; records attempts even when Android would reject them. */
class CommonFunctionDispatchActivity : Activity() {
    val attempts = mutableListOf<Intent>()
    var handoffFailure: RuntimeException? = null
    override fun startActivity(intent: Intent) {
        attempts += Intent(intent)
        handoffFailure?.let { throw it }
    }
}

/** Inject malformed resolver metadata directly: ordinary PM fixtures filter disabled entries out
 * before dispatch can inspect them, which would accidentally test the null-response path instead. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class CommonFunctionPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation
    override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? {
        if (!intercept) return super.resolveActivity(intent, flags)
        queries += Intent(intent)
        return response
    }

    companion object {
        var intercept = false
        var response: ResolveInfo? = null
        val queries = mutableListOf<Intent>()
        @JvmStatic @Resetter fun resetCommonFunctionState() { intercept = false; response = null; queries.clear() }
    }
}
