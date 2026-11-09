package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.CancellationSignal
import android.os.Looper
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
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

/** Controlled PackageManager and handoff only; no real Alipay installation or target-screen verification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [AppFunctionBackendPackageManager::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAppFunctionShortcutsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = AppFunctionBackendPackageManager.OWNER
    private val scan get() = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }

    @Before fun reset() {
        AppFunctionBackendPackageManager.resetFixture()
        NativeShortcutSearch.invalidate()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps).setHasShortcutHostPermission(false)
    }
    @After fun release() { AppFunctionBackendPackageManager.resetFixture(); NativeShortcutSearch.invalidate() }
    private fun <T> background(block: () -> T): T {
        val work = FutureTask { block() }
        Thread(work, "function-shortcut-test").apply { isDaemon = true }.start()
        return work.get(8, TimeUnit.SECONDS)
    }
    private fun data() = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) }
    private fun row() = data().rows.single { it.catalogEntry?.key == scan.key }
    private fun open(activity: AppFunctionBackendActivity, selected: SearchAppShortcuts.Row,
                     current: () -> Boolean = { true }): Result<Unit> {
        var result: Result<Unit>? = null
        SearchAppShortcuts.openAsync(activity, selected, current) { result = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (result == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return requireNotNull(result) { "function shortcut callback timed out" }
    }

    @Test fun localPreviewPrecedesEveryPlatformQueryAndUnknownHandlerStillUsesTheExactPackageWithoutSaving() {
        var preview: SearchAppShortcuts.Data? = null
        val loaded = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) { partial ->
            assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
            assertTrue(AppFunctionBackendPackageManager.queries.isEmpty())
            assertEquals("pending", partial.systemStatus)
            preview = partial
        } }
        assertEquals(setOf("alipay-scan", "alipay-paycode"), requireNotNull(preview).rows.map { it.catalogEntry!!.key }.toSet())
        assertEquals("host_permission_required", loaded.systemStatus)
        assertTrue(loaded.rows.all { !it.saved && it.source == "内置方案 · 未验证（社区）" })
        assertTrue(AppFunctionBackendPackageManager.queries.all { it.`package` == owner })
        val before = NativeRouteStore.loadAll(app)
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            open(controller.get(), loaded.rows.single { it.catalogEntry?.key == scan.key }).getOrThrow()
            val target = controller.get().launches.single()
            assertEquals(Intent.ACTION_VIEW, target.action)
            assertEquals(owner, target.`package`)
            assertNull(target.component)
            assertEquals("alipays://platformapi/startapp?saId=10000007", target.dataString)
            assertEquals(before, NativeRouteStore.loadAll(app))
        } finally { controller.pause().stop().destroy() }
        assertTrue(background { SearchAppShortcuts.load(app, "org.example.unrelated", CancellationSignal()) }.rows.isEmpty())
    }

    @Test fun explicitSaveIsSearchableAndExactTargetReusePreservesIdentityAliasIconDockAndOrder() {
        val selected = row()
        val defaults = NativeRouteStore.loadAll(app)
        background { SearchAppShortcuts.save(app, selected); SearchAppShortcuts.save(app, selected) }
        val added = NativeRouteStore.loadAll(app)
        val created = added.single { SearchAppFunctionShortcuts.sameTarget(it, scan) }
        assertEquals(defaults + created, added)
        assertEquals(created.id, NativeLocalSearch.configuredShortcuts("支付宝扫码", added).single().routeRuleId)
        val customized = created.copy(name = "我的扫码", alias = "my_scan", iconKey = "globe", showInDock = true)
        val similarTitle = created.copy(id = "unrelated-same-title", urlTemplate = "example://different", packageName = "org.example.unrelated")
        val reordered = listOf(customized, similarTitle) + defaults
        NativeRouteStore.save(app, reordered)
        background { SearchAppShortcuts.save(app, selected) }
        assertEquals(reordered, NativeRouteStore.loadAll(app))
        val rendered = data()
        assertTrue(rendered.rows.none { it.catalogEntry?.key == scan.key })
        val existing = rendered.rows.single { it.item.routeRuleId == created.id }
        assertTrue(existing.saved)
        assertEquals(customized, existing.item.configuredRule)
        assertEquals("内置方案 · 未验证（社区）", existing.source)
        assertEquals(created.id, NativeLocalSearch.configuredShortcuts("my_scan", reordered).single().routeRuleId)
    }

    @Test fun disabledOrCorruptRulesCannotBeBypassedByAStaleBuiltInRow() {
        val selected = row()
        val disabled = SearchEntryCatalog.toRule(scan).copy(enabled = false, alias = "keep", showInDock = true)
        val existing = NativeRouteStore.defaults() + disabled
        NativeRouteStore.save(app, existing)
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertEquals(existing, NativeRouteStore.loadAll(app))
        val listed = data()
        assertTrue(listed.rows.none { it.catalogEntry?.key == scan.key || it.item.routeRuleId == disabled.id })
        assertTrue(listed.warnings.any { it.contains("停用") })
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            assertTrue(open(controller.get(), selected).isFailure)
            assertTrue(controller.get().launches.isEmpty())
            val raw = "{damaged-rules"
            app.getSharedPreferences("search_rules_v1", Context.MODE_PRIVATE).edit().putString("rules", raw).commit()
            var preview: SearchAppShortcuts.Data? = null
            val damaged = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) { preview = it } }
            assertTrue(requireNotNull(preview).rows.isEmpty())
            assertTrue(damaged.rows.isEmpty())
            assertTrue(damaged.warnings.any { it.contains("读取失败") })
            assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
            assertTrue(open(controller.get(), selected).isFailure)
            assertEquals(raw, app.getSharedPreferences("search_rules_v1", Context.MODE_PRIVATE).getString("rules", null))
            assertTrue(controller.get().launches.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hidingDuringTheProbePreventsSavingAndPublishingTheOldRow() {
        val selected = row()
        val before = NativeRouteStore.loadAll(app)
        AppFunctionBackendPackageManager.onViewQuery = {
            SearchAppChoices.update(app, null, SearchPersonalPolicy.AppChoice(owner, "支付宝", hidden = true, hideShortcuts = true))
        }
        val outcome = background { runCatching { SearchAppShortcuts.save(app, selected) } }
        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull()?.message.orEmpty().contains("快捷入口已从搜索隐藏"))
        assertEquals(before, NativeRouteStore.loadAll(app))
        assertTrue(background { SearchAppChoices.load(app).getValue(owner).hideShortcuts })
        val hidden = data()
        assertEquals("hidden", hidden.systemStatus)
        assertTrue(hidden.rows.isEmpty())
    }

    @Test fun restrictionsAndSessionAreCheckedAgainAndTheFinalResolverCannotOutliveTheSession() {
        val selected = row()
        val before = NativeRouteStore.loadAll(app)
        val current = AtomicBoolean(true)
        AppFunctionBackendPackageManager.onViewQuery = { current.set(false) }
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) { current.get() } } }.isFailure)
        assertEquals(before, NativeRouteStore.loadAll(app))
        AppFunctionBackendPackageManager.appEnabled = false
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        AppFunctionBackendPackageManager.appEnabled = true
        AppFunctionBackendPackageManager.restricted = true
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertTrue(data().rows.isEmpty())
        AppFunctionBackendPackageManager.restricted = false
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            current.set(true)
            AppFunctionBackendPackageManager.onResolve = { current.set(false) }
            assertTrue(open(controller.get(), selected) { current.get() }.isFailure)
            assertTrue(controller.get().launches.isEmpty())
            current.set(true)
            AppFunctionBackendPackageManager.onResolve = {
                NativeRouteStore.save(app, before + SearchEntryCatalog.toRule(scan).copy(enabled = false))
            }
            assertTrue(open(controller.get(), selected) { current.get() }.isFailure)
            assertTrue(controller.get().launches.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }
}

class AppFunctionBackendActivity : Activity() {
    val launches = mutableListOf<Intent>()
    override fun startActivity(intent: Intent) { launches += Intent(intent) }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class AppFunctionBackendPackageManager : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.`package` != null) {
            queries += Intent(intent)
            if (intent.action == Intent.ACTION_VIEW && intent.`package` == OWNER) {
                onViewQuery?.let { onViewQuery = null; it() }
                if (restricted) return mutableListOf(ResolveInfo().apply {
                    activityInfo = ActivityInfo().apply {
                        packageName = OWNER; name = "$OWNER.Restricted"; exported = false; enabled = true
                        applicationInfo = info()
                    }
                })
            }
            return mutableListOf()
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (packageName == OWNER) info() else super.getApplicationInfo(packageName, flags)
    @Implementation override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? {
        if (intent.action == Intent.ACTION_VIEW && intent.`package` == OWNER) {
            onResolve?.let { onResolve = null; it() }
            return null // Package visibility may hide the handler; Android remains the final launch boundary.
        }
        return super.resolveActivity(intent, flags)
    }
    private fun info() = ApplicationInfo().apply { packageName = OWNER; enabled = appEnabled; nonLocalizedLabel = "支付宝" }
    companion object {
        const val OWNER = "com.eg.android.AlipayGphone"
        val queries = mutableListOf<Intent>()
        var appEnabled = true
        var restricted = false
        var onViewQuery: (() -> Unit)? = null
        var onResolve: (() -> Unit)? = null
        @JvmStatic @Resetter fun resetFixture() { queries.clear(); appEnabled = true; restricted = false; onViewQuery = null; onResolve = null }
    }
}
