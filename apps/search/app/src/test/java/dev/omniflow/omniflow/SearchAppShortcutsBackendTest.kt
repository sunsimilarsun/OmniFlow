package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.content.pm.ShortcutInfo
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.UserHandle
import java.lang.reflect.Proxy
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSigningInfo
import org.robolectric.shadows.ShadowLauncherApps
import org.robolectric.util.ReflectionHelpers
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** A synthetic installed APK's resource XML, PackageManager metadata and dispatch boundary.
 * No third-party app is installed or claimed to work by these tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BackendAppShortcutPackageManager::class, BackendAppShortcutLauncher::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAppShortcutsBackendTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = BackendAppShortcutPackageManager.OWNER

    @Before fun reset() {
        BackendAppShortcutPackageManager.resetFixture()
        BackendAppShortcutLauncher.resetFixture()
        NativeShortcutSearch.invalidate()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps).setHasShortcutHostPermission(false)
    }
    @After fun finish() { BackendAppShortcutPackageManager.resetFixture(); BackendAppShortcutLauncher.resetFixture(); NativeShortcutSearch.invalidate() }
    private fun <T> background(block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "backend-shortcut-fixture").apply { isDaemon = true }.start()
        return task.get(8, TimeUnit.SECONDS)
    }
    private fun data() = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) }
    private fun row() = data().rows.single { it.item.kind == "static_shortcut" }
    private fun saved() = background { NativeStaticShortcutStore.load(app) }
    private fun open(activity: BackendAppShortcutActivity, row: SearchAppShortcuts.Row,
                     current: () -> Boolean = { true }): Result<Unit> {
        var completed: Result<Unit>? = null
        SearchAppShortcuts.openAsync(activity, row, current) { completed = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (completed == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return requireNotNull(completed) { "shortcut callback timed out" }
    }

    @Test fun scopedStaticDeclarationWorksWithoutHostAndOnlyLongPressPersistsSearchableReference() {
        val loaded = data()
        assertEquals("host_permission_required", loaded.systemStatus)
        assertEquals(1, loaded.rows.size)
        assertTrue(loaded.warnings.any { it.contains("2 个静态入口受限") })
        assertFalse(loaded.truncated)
        assertTrue(BackendAppShortcutPackageManager.launcherPackages.isNotEmpty())
        assertTrue(BackendAppShortcutPackageManager.launcherPackages.all { it == owner })
        val selected = loaded.rows.single()
        assertFalse(selected.saved)
        val controller = Robolectric.buildActivity(BackendAppShortcutActivity::class.java).setup()
        try {
            open(controller.get(), selected).getOrThrow()
            val target = controller.get().stacks.single().single()
            assertEquals(ComponentName(owner, "$owner.Scan"), target.component)
            assertEquals(owner, target.`package`)
            assertEquals("fixture://scan?mode=photo", target.dataString)
            assertTrue(saved().isEmpty())
            background { SearchAppShortcuts.save(app, selected); SearchAppShortcuts.save(app, selected) }
            assertEquals(listOf(selected.staticRef), saved())
            assertTrue(row().saved)
            val search = background { SearchStaticShortcutQuery.search(app, "扫码", CancellationSignal()) { true } }
            assertEquals(listOf("scan"), search.items.map { it.shortcutId })
            assertEquals(selected.staticRef!!.fingerprint, search.items.single().contentId)
            open(controller.get(), row()).getOrThrow()
            assertEquals(2, controller.get().stacks.size)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun saveRechecksTokenAndHiddenPreferenceAfterPlatformValidationWithoutWriting() {
        val selected = row()
        val active = AtomicBoolean(true)
        BackendAppShortcutPackageManager.onPackageRead = { active.set(false) }
        val canceled = background { runCatching { SearchAppShortcuts.save(app, selected) { active.get() } } }
        assertTrue(canceled.isFailure)
        assertTrue(saved().isEmpty())

        BackendAppShortcutPackageManager.onPackageRead = {
            SearchAppChoices.update(app, null, SearchPersonalPolicy.AppChoice(owner, "示例", hidden = true, hideShortcuts = true))
        }
        val hidden = background { runCatching { SearchAppShortcuts.save(app, selected) } }
        assertTrue(hidden.isFailure)
        assertTrue(saved().isEmpty())
        val loaded = data()
        assertEquals("hidden", loaded.systemStatus)
        assertTrue(loaded.rows.isEmpty())
    }

    @Test fun disabledScopeOrChangedPackageCannotSaveAnOldVisibleRow() {
        val selected = row()
        BackendAppShortcutPackageManager.onPackageRead = {
            val prefs = OmniUiPreferences.read(app)
            OmniUiPreferences.write(app, prefs.copy(scopes = prefs.scopes.copy(apps = false)))
        }
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertTrue(saved().isEmpty())
        OmniUiPreferences.write(app, SearchUiPreferences())
        BackendAppShortcutPackageManager.version++
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertTrue(saved().isEmpty())
    }

    @Test fun finalStaticLaunchGuardStopsAPlatformCheckThatOutlivesTheMenu() {
        val selected = row()
        val controller = Robolectric.buildActivity(BackendAppShortcutActivity::class.java).setup()
        try {
            val current = AtomicBoolean(true)
            BackendAppShortcutPackageManager.onMainTargetRead = { current.set(false) }
            assertTrue(open(controller.get(), selected) { current.get() }.isFailure)
            assertTrue(controller.get().stacks.isEmpty())
            assertTrue(saved().isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun corruptStoreRemainsIntactAndDoesNotTurnDiscoveryIntoAFalseSavedState() {
        val raw = "{broken-but-preserved"
        app.getSharedPreferences("search_static_shortcut_refs_v1", Context.MODE_PRIVATE)
            .edit().putString("refs", raw).commit()
        val loaded = data()
        assertEquals(1, loaded.rows.size)
        assertFalse(loaded.rows.single().saved)
        assertTrue(loaded.warnings.any { it.contains("已保存静态入口 读取失败") })
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, loaded.rows.single()) } }.isFailure)
        assertEquals(raw, app.getSharedPreferences("search_static_shortcut_refs_v1", Context.MODE_PRIVATE).getString("refs", null))
    }

    @Test fun mergeUsesPublisherAndIdAndKeepsExistingSelectedStaticPath() {
        val ref = row().staticRef!!
        val system = listOf(NativeShortcutSearch.Entry(owner, "scan", "扫码入口", true, false),
            NativeShortcutSearch.Entry(owner, "different", "扫码入口", true, false),
            NativeShortcutSearch.Entry("org.example.other", "other", "扫码入口", true, false))
        val candidates = listOf(NativeStaticShortcuts.Candidate(ref, 1, null),
            NativeStaticShortcuts.Candidate(ref.copy(shortcutId = "blocked"), 1, "受限"))
        val projected = SearchAppShortcuts.composeRows(owner, system, candidates, emptyList(), listOf(ref), emptyList(), emptyList())
        assertEquals(2, projected.size)
        assertEquals("static_shortcut", projected.single { it.item.shortcutId == "scan" }.item.kind)
        assertTrue(projected.single { it.item.shortcutId == "scan" }.saved)
        assertFalse(projected.single { it.item.shortcutId == "different" }.saved)
        val systemRef = NativeSystemShortcutStore.Ref(owner, "scan", "扫码入口")
        val bookmarked = SearchAppShortcuts.composeRows(owner, system, candidates, listOf(systemRef), listOf(ref), emptyList(), emptyList())
        assertEquals("shortcut", bookmarked.single { it.item.shortcutId == "scan" }.item.kind)
    }

    @Test fun disabledConfiguredRowIsNotReenabledOrDuplicatedByLongPress() {
        val rule = NativeRouteStore.Rule("backend-configured", "扫码入口", "scan", "", "specifiedApp", "activity", owner, "$owner.Scan")
        NativeRouteStore.save(app, listOf(rule))
        val selected = data().rows.single { it.item.kind == "configured_shortcut" }
        background { SearchAppShortcuts.save(app, selected) }
        assertEquals(listOf(rule), NativeRouteStore.loadAll(app))
        NativeRouteStore.save(app, listOf(rule.copy(enabled = false)))
        assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
        assertEquals(listOf(rule.copy(enabled = false)), NativeRouteStore.loadAll(app))
        assertTrue(data().rows.none { it.item.kind == "configured_shortcut" })
    }

    @Test fun pickedSelectionUsesRestoredSafeFlagsAndRejectsAChangedIntentWithTheSameIdAndName() {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.Scan"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val entry = NativePickedShortcutStore.add(app,
            NativePickedShortcutStore.Draft("选择器入口", owner, intent.toUri(Intent.URI_INTENT_SCHEME)), "选择器入口")
        val selected = data().rows.single { it.item.kind == "picked_shortcut" }
        assertEquals(entry, selected.pickedEntry)
        val controller = Robolectric.buildActivity(BackendAppShortcutActivity::class.java).setup()
        try {
            open(controller.get(), selected).getOrThrow()
            assertEquals(0, controller.get().launches.single().flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
            assertNotEquals(0, controller.get().launches.single().flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            val replacement = intent.setComponent(ComponentName(owner, "$owner.Other"))
            val raw = JSONObject().put("version", 1).put("entries", JSONArray().put(JSONObject()
                .put("id", entry.id).put("label", entry.label).put("owner", entry.owner)
                .put("intentUri", replacement.toUri(Intent.URI_INTENT_SCHEME)))).toString()
            app.getSharedPreferences("search_picked_shortcuts_v1", Context.MODE_PRIVATE).edit().putString("entries", raw).commit()
            assertTrue(open(controller.get(), selected).isFailure)
            assertTrue(background { runCatching { SearchAppShortcuts.save(app, selected) } }.isFailure)
            assertEquals(1, controller.get().launches.size)
            assertEquals(raw, app.getSharedPreferences("search_picked_shortcuts_v1", Context.MODE_PRIVATE).getString("entries", null))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun existingManualActivityShortcutStillOpensWithoutAStandardSearchDeclaration() {
        val rule = NativeRouteStore.Rule("backend-manual", "手动入口", "manual", "", "specifiedApp", "activity", owner, "$owner.Scan")
        NativeRouteStore.save(app, listOf(rule))
        val selected = data().rows.single { it.item.kind == "configured_shortcut" }
        val controller = Robolectric.buildActivity(BackendAppShortcutActivity::class.java).setup()
        try {
            open(controller.get(), selected).getOrThrow()
            assertEquals(ComponentName(owner, "$owner.Scan"), controller.get().launches.single().component)
            assertEquals(Intent.ACTION_MAIN, controller.get().launches.single().action)
        } finally { controller.pause().stop().destroy() }
    }

    private fun publishedSystem() {
        val launcher = shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
        launcher.setHasShortcutHostPermission(true)
        launcher.addDynamicShortcut(ShortcutInfo.Builder(object : ContextWrapper(app) {
            override fun getPackageName() = owner
        }, "published").setShortLabel("Z 标准系统入口").setActivity(ComponentName(owner, "$owner.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.Scan"))).build())
    }

    @Test fun slowSystemSourceDoesNotHideTheStaticDeclarationAndLoadHasAnInternalDeadline() {
        publishedSystem()
        val gate = BackendAppShortcutGate()
        BackendAppShortcutLauncher.gate = gate
        val partials = mutableListOf<SearchAppShortcuts.Data>()
        val result = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) { partials += it } }
        assertEquals(0L, gate.entered.count)
        assertEquals(1L, gate.release.count) // Caller returned without a user cancel or a platform response.
        assertTrue(partials.any { it.standardPending && it.rows.any { row -> row.item.kind == "static_shortcut" } })
        assertEquals("timeout", result.systemStatus)
        assertFalse(result.standardPending)
        assertTrue(result.rows.any { it.item.kind == "static_shortcut" })
        assertTrue(result.warnings.any { it.contains("系统快捷方式读取超时") })
    }

    @Test fun slowStaticSourceDoesNotHideSystemResultsAndExtendedFlagFallbackIsVisible() {
        publishedSystem()
        BackendAppShortcutLauncher.rejectExtended = true
        val gate = BackendAppShortcutGate()
        BackendAppShortcutPackageManager.gate = gate
        val partials = mutableListOf<SearchAppShortcuts.Data>()
        val result = background { SearchAppShortcuts.load(app, owner, CancellationSignal()) { partials += it } }
        assertEquals(0L, gate.entered.count)
        assertEquals(1L, gate.release.count)
        assertTrue(partials.any { it.standardPending && it.rows.any { row -> row.item.kind == "shortcut" } })
        assertEquals("available", result.systemStatus)
        assertFalse(result.standardPending)
        assertEquals("published", result.rows.single().item.shortcutId)
        assertTrue(result.warnings.any { it.contains("静态快捷方式读取超时") })
        assertTrue(result.warnings.any { it.contains("拒绝扩展类型") })
        assertTrue(BackendAppShortcutLauncher.packages.all { it == owner })
    }

    @Test fun savedStandardReferencesPrecedePickedAndConfiguredEvenWhenTheirNamesSortLater() {
        val ref = row().staticRef!!.copy(label = "Y 静态引用")
        val rule = NativeRouteStore.Rule("order-configured", "A 手动入口", "", "", "specifiedApp", "activity", owner, "$owner.Scan")
        val picked = NativePickedShortcutStore.Entry("43bb4332-58a4-4e84-8e6d-e1a32c799e60", "A 已选择", owner,
            Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.Scan")).toUri(Intent.URI_INTENT_SCHEME))
        val rows = SearchAppShortcuts.composeRows(owner, emptyList(), emptyList(),
            listOf(NativeSystemShortcutStore.Ref(owner, "system-ref", "Z 系统引用")), listOf(ref), listOf(picked), listOf(rule))
        assertEquals(listOf("static_shortcut", "shortcut", "picked_shortcut", "configured_shortcut"), rows.map { it.item.kind })
        assertTrue(rows.all { it.saved })
        assertEquals(ref, rows.first().staticRef)
    }

    @Test fun damagedImportedAndRouteStoresDoNotClearOrHideRunnableStandardDeclarations() {
        val malformed = "{damaged-local-configuration"
        app.getSharedPreferences("search_rules_v1", Context.MODE_PRIVATE).edit().putString("rules", malformed).commit()
        app.getSharedPreferences("search_app_shortcut_candidates_v1", Context.MODE_PRIVATE).edit().putString("candidates", malformed).commit()
        val result = data()
        assertEquals(listOf("static_shortcut"), result.rows.map { it.item.kind })
        assertTrue(result.warnings.any { it.contains("已配置快捷入口 读取失败") })
        assertTrue(result.warnings.any { it.contains("导入候选 读取失败") })
        assertEquals(malformed, app.getSharedPreferences("search_rules_v1", Context.MODE_PRIVATE).getString("rules", null))
        assertEquals(malformed, app.getSharedPreferences("search_app_shortcut_candidates_v1", Context.MODE_PRIVATE).getString("candidates", null))
    }
}

class BackendAppShortcutActivity : Activity() {
    val stacks = mutableListOf<List<Intent>>()
    val launches = mutableListOf<Intent>()
    override fun startActivities(intents: Array<out Intent>) { stacks += intents.map(::Intent) }
    override fun startActivity(intent: Intent) { launches += Intent(intent) }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class BackendAppShortcutPackageManager : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            launcherPackages += intent.`package`
            if (intent.`package` != OWNER) return mutableListOf()
            gate?.await()
            return mutableListOf(ResolveInfo().apply { activityInfo = component("$OWNER.Main").apply {
                metaData = Bundle().apply { putInt(NativeStaticShortcuts.METADATA, XML_ID) }
            } })
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation override fun getPackageInfo(packageName: String, flags: Int): PackageInfo {
        if (packageName != OWNER) return super.getPackageInfo(packageName, flags)
        onPackageRead?.let { onPackageRead = null; it() }
        return PackageInfo().apply {
            this.packageName = OWNER; applicationInfo = application(); longVersionCode = version; lastUpdateTime = 1L
            signingInfo = SigningInfo().also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("fixture-signature".toByteArray()))) }
        }
    }
    @Implementation override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo {
        if (component.packageName != OWNER) return super.getActivityInfo(component, flags)
        if (Looper.myLooper() == Looper.getMainLooper()) onMainTargetRead?.let { onMainTargetRead = null; it() }
        return component(component.className)
    }
    @Implementation override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (packageName == OWNER) application() else super.getApplicationInfo(packageName, flags)
    @Implementation override fun getApplicationEnabledSetting(packageName: String): Int =
        if (packageName == OWNER) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else super.getApplicationEnabledSetting(packageName)
    @Implementation override fun getComponentEnabledSetting(component: ComponentName): Int =
        if (component.packageName == OWNER) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else super.getComponentEnabledSetting(component)
    @Implementation override fun getResourcesForApplication(info: ApplicationInfo): Resources =
        if (info.packageName == OWNER) RuntimeEnvironment.getApplication().resources else super.getResourcesForApplication(info)
    @Implementation fun getXml(packageName: String, resource: Int, info: ApplicationInfo?): XmlResourceParser? {
        if (packageName != OWNER || resource != XML_ID) return null
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser().apply {
            setInput(requireNotNull(BackendAppShortcutPackageManager::class.java.classLoader!!.getResourceAsStream("backend-app-shortcuts.xml")), "UTF-8")
        }
        return Proxy.newProxyInstance(XmlResourceParser::class.java.classLoader, arrayOf(XmlResourceParser::class.java)) { _, method, args ->
            when (method.name) {
                "close" -> Unit
                "getAttributeResourceValue" -> args!!.last()
                "getAttributeBooleanValue" -> parser.getAttributeValue(args!![0] as String?, args[1] as String)?.toBooleanStrictOrNull() ?: args[2]
                else -> XmlPullParser::class.java.getMethod(method.name, *method.parameterTypes).invoke(parser, *(args ?: emptyArray()))
            }
        } as XmlResourceParser
    }
    private fun application() = ApplicationInfo().apply { packageName = OWNER; enabled = true; nonLocalizedLabel = "示例应用" }
    private fun component(name: String) = ActivityInfo().apply {
        packageName = OWNER; this.name = name; exported = true; enabled = true; applicationInfo = application()
    }
    companion object {
        const val OWNER = "org.example.backendmenu"
        private const val XML_ID = 0x7f0f0001
        val launcherPackages = mutableListOf<String?>()
        var version = 1L
        var onPackageRead: (() -> Unit)? = null
        var onMainTargetRead: (() -> Unit)? = null
        @Volatile var gate: BackendAppShortcutGate? = null
        @JvmStatic @Resetter fun resetFixture() { gate?.release?.countDown(); gate = null; launcherPackages.clear(); version = 1L; onPackageRead = null; onMainTargetRead = null }
    }
}

class BackendAppShortcutGate {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    fun await() {
        entered.countDown()
        try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}

@Implements(LauncherApps::class)
class BackendAppShortcutLauncher : ShadowLauncherApps() {
    @Implementation override fun getShortcuts(query: LauncherApps.ShortcutQuery, user: UserHandle): MutableList<ShortcutInfo> {
        val owner = ReflectionHelpers.getField<String?>(query, "mPackage")
        packages += owner
        gate?.await()
        val flags = ReflectionHelpers.getField<Int>(query, "mQueryFlags")
        val base = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        if (rejectExtended && flags != base) throw SecurityException("fixture rejects cached/other-launcher flags")
        return super.getShortcuts(query, user).orEmpty().toMutableList()
    }
    companion object {
        @Volatile var gate: BackendAppShortcutGate? = null
        var rejectExtended = false
        val packages = mutableListOf<String?>()
        @JvmStatic @Resetter fun resetFixture() { gate?.release?.countDown(); gate = null; rejectExtended = false; packages.clear() }
    }
}
