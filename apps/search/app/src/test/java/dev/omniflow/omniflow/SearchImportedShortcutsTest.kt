package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.CancellationSignal
import android.os.Looper
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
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

/** Arbitrary imported packages with controlled PackageManager responses; no third-party process runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [AppFunctionBackendPackageManager::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchImportedShortcutsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = AppFunctionBackendPackageManager.OWNER
    private val scan = SearchImportedShortcutRegistry.Entry("demo-scan", "示例扫码", AppFunctionBackendPackageManager.OWNER, "fixtureapp://scan?mode=photo")
    private val other = SearchImportedShortcutRegistry.Entry("other-view", "其他应用入口", "org.example.other", "anotherapp://view")
    private fun raw(entries: List<SearchImportedShortcutRegistry.Entry>) = JSONObject().put("schemaVersion", 1)
        .put("shortcuts", JSONArray().apply { entries.forEach { put(JSONObject().put("id", it.id)
            .put("name", it.name).put("packageName", it.packageName).put("uri", it.uri)) } }).toString()

    @Before fun reset() {
        AppFunctionBackendPackageManager.resetFixture()
        NativeShortcutSearch.invalidate()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        SearchImportedShortcutRegistry.replaceCustom(app, raw(listOf(scan, other)))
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
    private fun row() = data().rows.single { it.importedEntry?.id == scan.id }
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
            if (preview == null) {
                assertTrue(AppFunctionBackendPackageManager.queries.isEmpty())
                assertEquals("pending", partial.systemStatus)
                assertTrue(partial.standardPending)
                preview = partial
            }
        } }
        assertEquals(listOf(scan), requireNotNull(preview).rows.map { it.importedEntry })
        assertEquals("host_permission_required", loaded.systemStatus)
        assertTrue(loaded.rows.all { !it.saved && it.source == "用户导入 · 未验证" })
        assertTrue(AppFunctionBackendPackageManager.queries.all { it.`package` == owner })
        val before = NativeRouteStore.loadAll(app)
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            open(controller.get(), loaded.rows.single { it.importedEntry?.id == scan.id }).getOrThrow()
            val target = controller.get().launches.single()
            assertEquals(Intent.ACTION_VIEW, target.action)
            assertEquals(owner, target.`package`)
            assertNull(target.component)
            assertEquals(scan.uri, target.dataString)
            assertEquals(before, NativeRouteStore.loadAll(app))
        } finally { controller.pause().stop().destroy() }
        assertTrue(background { SearchAppShortcuts.load(app, "org.example.unrelated", CancellationSignal()) }.rows.isEmpty())
        assertTrue(background { SearchAppShortcuts.load(app, "com.eg.android.AlipayGphone", CancellationSignal()) }.rows.isEmpty())
    }

    @Test fun explicitSaveIsSearchableAndExactTargetReusePreservesIdentityAliasIconDockAndOrder() {
        val selected = row()
        val defaults = NativeRouteStore.loadAll(app)
        background { SearchAppShortcuts.save(app, selected); SearchAppShortcuts.save(app, selected) }
        val added = NativeRouteStore.loadAll(app)
        val created = added.single { SearchImportedShortcuts.sameTarget(it, scan) }
        assertEquals(defaults + created, added)
        assertEquals(created.id, NativeLocalSearch.configuredShortcuts("示例扫码", added).single().routeRuleId)
        val customized = created.copy(name = "我的扫码", alias = "my_scan", iconKey = "globe", showInDock = true)
        val similarTitle = created.copy(id = "unrelated-same-title", urlTemplate = "example://different", packageName = "org.example.unrelated")
        val reordered = listOf(customized, similarTitle) + defaults
        NativeRouteStore.save(app, reordered)
        background { SearchAppShortcuts.save(app, selected) }
        assertEquals(reordered, NativeRouteStore.loadAll(app))
        val rendered = data()
        assertTrue(rendered.rows.none { it.importedEntry?.id == scan.id })
        val existing = rendered.rows.single { it.item.routeRuleId == created.id }
        assertTrue(existing.saved)
        assertEquals(customized, existing.item.configuredRule)
        assertEquals("已配置快捷入口", existing.source)
        assertEquals(created.id, NativeLocalSearch.configuredShortcuts("my_scan", reordered).single().routeRuleId)
    }

    @Test fun disabledOrCorruptRulesCannotBeBypassedByAStaleImportedRow() {
        val selected = row()
        val disabled = SearchImportedShortcutRegistry.toRule(scan).copy(enabled = false, alias = "keep", showInDock = true)
        val existing = NativeRouteStore.defaults() + disabled
        NativeRouteStore.save(app, existing)
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertEquals(existing, NativeRouteStore.loadAll(app))
        val listed = data()
        assertTrue(listed.rows.none { it.importedEntry?.id == scan.id || it.item.routeRuleId == disabled.id })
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
            SearchAppChoices.update(app, null, SearchPersonalPolicy.AppChoice(owner, "示例应用", hidden = true, hideShortcuts = true))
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
        assertEquals(scan, data().rows.single().importedEntry) // Imported candidates are explicitly unverified.
        AppFunctionBackendPackageManager.restricted = false
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            current.set(true)
            AppFunctionBackendPackageManager.onResolve = { current.set(false) }
            assertTrue(open(controller.get(), selected) { current.get() }.isFailure)
            assertTrue(controller.get().launches.isEmpty())
            current.set(true)
            AppFunctionBackendPackageManager.onResolve = {
                NativeRouteStore.save(app, before + SearchImportedShortcutRegistry.toRule(scan).copy(enabled = false))
            }
            assertTrue(open(controller.get(), selected) { current.get() }.isFailure)
            assertTrue(controller.get().launches.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun replacingCandidatesDuringProbeOrFinalDispatchInvalidatesOldSelectionWithoutChangingSavedRoutes() {
        val selected = row()
        val before = NativeRouteStore.loadAll(app)
        val changed = scan.copy(uri = "fixtureapp://different")
        AppFunctionBackendPackageManager.onViewQuery = {
            SearchImportedShortcutRegistry.replaceCustom(app, raw(listOf(changed, other)))
        }
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertEquals(before, NativeRouteStore.loadAll(app))
        SearchImportedShortcutRegistry.replaceCustom(app, raw(listOf(scan, other)))
        val controller = Robolectric.buildActivity(AppFunctionBackendActivity::class.java).setup()
        try {
            AppFunctionBackendPackageManager.onResolve = {
                SearchImportedShortcutRegistry.replaceCustom(app, raw(listOf(changed, other)))
            }
            assertTrue(open(controller.get(), selected).isFailure)
            assertTrue(controller.get().launches.isEmpty())
            assertEquals(before, NativeRouteStore.loadAll(app))
            SearchImportedShortcutRegistry.replaceCustom(app, raw(listOf(scan, other)))
            val currentRow = row()
            background { SearchAppShortcuts.save(app, currentRow) }
            val saved = NativeRouteStore.loadAll(app)
            SearchImportedShortcutRegistry.replaceCustom(app, raw(emptyList()))
            assertEquals(saved, NativeRouteStore.loadAll(app))
            assertTrue(data().rows.single().saved)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun candidateReplacementCannotCommitBetweenItsValidationAndTheSavedRouteCommit() {
        val selected = row()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockedContext = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val preferences = super.getSharedPreferences(name, mode)
                if (name != "search_rules_v1") return preferences
                return object : SharedPreferences by preferences {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = preferences.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                                editor.putString(key, value); return this
                            }
                            override fun commit(): Boolean {
                                entered.countDown()
                                check(release.await(5, TimeUnit.SECONDS)) { "route commit gate timed out" }
                                return editor.commit()
                            }
                        }
                    }
                }
            }
        }
        val saving = FutureTask { SearchAppShortcuts.save(blockedContext, selected) }
        Thread(saving, "imported-route-commit").apply { isDaemon = true }.start()
        val replacementStarted = CountDownLatch(1)
        val replacing = FutureTask {
            replacementStarted.countDown()
            SearchImportedShortcutRegistry.replaceCustom(app, raw(emptyList()))
        }
        val replacementThread = Thread(replacing, "candidate-replacement").apply { isDaemon = true }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            replacementThread.start()
            assertTrue(replacementStarted.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!replacing.isDone && replacementThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline)
                Thread.sleep(5)
            assertEquals("replacement must wait until the entire authoritative route commit completes",
                Thread.State.BLOCKED, replacementThread.state)
            assertFalse(replacing.isDone)
        } finally { release.countDown() }
        saving.get(5, TimeUnit.SECONDS)
        replacing.get(5, TimeUnit.SECONDS)
        assertTrue(SearchImportedShortcutRegistry.load(app).entries.isEmpty())
        assertEquals(1, NativeRouteStore.loadAll(app).count { SearchImportedShortcuts.sameTarget(it, scan) })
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
    private fun info() = ApplicationInfo().apply { packageName = OWNER; enabled = appEnabled; nonLocalizedLabel = "示例应用" }
    companion object {
        const val OWNER = "org.example.importedfixture"
        val queries = mutableListOf<Intent>()
        var appEnabled = true
        var restricted = false
        var onViewQuery: (() -> Unit)? = null
        var onResolve: (() -> Unit)? = null
        @JvmStatic @Resetter fun resetFixture() { queries.clear(); appEnabled = true; restricted = false; onViewQuery = null; onResolve = null }
    }
}
