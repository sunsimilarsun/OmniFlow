package dev.omniflow.omniflow

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ShortcutInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.UserHandle
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowLauncherApps
import org.robolectric.util.ReflectionHelpers

/** Actual Main/menu/import/store flow with arbitrary publishers and a controlled resolver.
 * No third-party process is run; handoff acceptance does not validate a destination screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [ImportedMenuPackageManagerShadow::class, ImportedMenuLauncherShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchImportedShortcutMenuFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.importalpha"
    private val other = "org.example.importbeta"
    private val importedName = "A导入功能"
    private val importedUri = "samplealpha://feature/open?mode=reader"
    private var currentPanel: FloatingSearchPanel? = null

    @Before fun prepare() {
        ImportedMenuPackageManagerShadow.resetGate()
        ImportedMenuLauncherShadow.resetLaunches()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        val launcher = app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val launcherShadow = Shadow.extract<ImportedMenuLauncherShadow>(launcher)
        launcherShadow.setHasShortcutHostPermission(true)
        fun shortcut(pkg: String, id: String, title: String) = ShortcutInfo.Builder(object : ContextWrapper(app) {
            override fun getPackageName() = pkg
        }, id).setShortLabel(title).setActivity(ComponentName(pkg, "$pkg.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(pkg, "$pkg.StandardEntry"))).build()
        launcherShadow.addDynamicShortcut(shortcut(owner, "alpha-standard", "标准动作甲"))
        launcherShadow.addDynamicShortcut(shortcut(other, "beta-standard", "标准动作乙"))
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        // These menu behavior tests do not measure cold ICU initialization. Use the real
        // transformer in bounded setup; Main still performs its actual lookup and matching.
        background(timeoutSeconds = 30) {
            listOf("示例甲", "示例乙", "标准动作甲", "标准动作乙", importedName).forEach { NativeLocalSearch.reading(it) }
        }
    }

    @After fun clearCaches() { ImportedMenuPackageManagerShadow.resetGate(); NativeLocalSearch.invalidateCaches() }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun texts(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        val visible = currentPanel?.let { "input=${it.input.text}; rows=${texts(it.results).take(20)}" }
        val workers = Thread.getAllStackTraces().entries.filter { "search" in it.key.name }
            .sortedBy { it.key.name }.take(8).joinToString("\n") { (thread, stack) ->
                "${thread.name}: ${thread.state}\n" + stack.take(12).joinToString("\n")
            }
        fail("Timed out: $note\n$visible\n$workers")
    }
    private fun <T> background(timeoutSeconds: Long = 5, block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-imported-menu-store").apply { isDaemon = true }.start()
        return task.get(timeoutSeconds, TimeUnit.SECONDS)
    }
    private fun rules() = background { NativeRouteStore.loadAll(app) }
    private fun importCandidate() = background {
        SearchImportedShortcutRegistry.replaceCustom(app, """{"schemaVersion":1,"shortcuts":[
          {"id":"alpha-reader","name":"$importedName","packageName":"$owner","uri":"$importedUri"}
        ]}""")
    }
    private fun drainActions() {
        repeat(3) {
            requireNotNull(SearchAsyncWorker.submit {}).get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
    private fun action(panel: FloatingSearchPanel, description: String) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString() == description
    }
    private fun savedHit(panel: FloatingSearchPanel) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString()?.startsWith("$importedName，") == true
    }
    private fun currentPresentation(activity: SearchMainActivity, raw: String, afterGeneration: Long): Boolean {
        val generation = ReflectionHelpers.getField<Long>(activity, "requestGeneration")
        if (generation <= afterGeneration || !ReflectionHelpers.getField<Boolean>(activity, "presentationComplete")) return false
        val rows = ReflectionHelpers.getField<Any?>(activity, "boundRows") ?: return false
        return ReflectionHelpers.getField<String>(rows, "raw") == raw &&
            ReflectionHelpers.getField<Long>(rows, "generation") == generation
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            currentPanel = panel
            await("Main configuration") { texts(panel.results).contains("来源与快捷入口") }
            panel.input.setText("示例")
            await("both arbitrary application cards") {
                action(panel, "示例甲，快捷入口") != null && action(panel, "示例乙，快捷入口") != null
            }
            block(controller, panel)
        } finally { currentPanel = null; controller.pause().stop().destroy() }
    }
    private fun list(dialog: AlertDialog) = views(dialog.window!!.decorView).filterIsInstance<ListView>().single()
    private fun rows(dialog: AlertDialog): List<SearchAppShortcuts.Row> {
        val adapter = list(dialog).adapter ?: return emptyList()
        return (0 until adapter.count).map { adapter.getItem(it) as SearchAppShortcuts.Row }
    }
    private fun openMenu(panel: FloatingSearchPanel, label: String = "示例甲", expected: Int = 2): AlertDialog {
        assertTrue(requireNotNull(action(panel, "$label，快捷入口")).performClick())
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        await("$label menu finished") {
            dialog.isShowing && if (expected == 0) texts(dialog.window!!.decorView).any { it.contains("尚未找到可用的标准快捷入口") }
            else rows(dialog).size == expected && list(dialog).isEnabled
        }
        return dialog
    }
    private fun click(dialog: AlertDialog, title: String) {
        val list = list(dialog)
        val position = rows(dialog).indexOfFirst { it.title == title }
        assertTrue("menu includes $title", position >= 0)
        list.performItemClick(list.adapter.getView(position, null, list), position, list.adapter.getItemId(position))
    }
    private fun longPress(dialog: AlertDialog, title: String) {
        val list = list(dialog)
        val position = rows(dialog).indexOfFirst { it.title == title }
        assertTrue("menu includes $title", position >= 0)
        assertTrue(list.onItemLongClickListener!!.onItemLongClick(list,
            list.adapter.getView(position, null, list), position, list.adapter.getItemId(position)))
    }

    @Test fun twoPublishersKeepTheirOwnStandardShortcutsAndStandardsPrecedeImportedCandidates() = main { controller, panel ->
        val first = openMenu(panel, expected = 1)
        assertEquals("标准动作甲", rows(first).single().title)
        assertEquals(owner, rows(first).single().item.packageName)
        click(first, "标准动作甲")
        await("first publisher standard shortcut opens") { ImportedMenuLauncherShadow.launches.size == 1 }
        assertEquals(owner to "alpha-standard", ImportedMenuLauncherShadow.launches.single())
        assertTrue(rules().none { it.packageName == owner })
        val second = openMenu(panel, "示例乙", expected = 1)
        assertEquals("标准动作乙", rows(second).single().title)
        assertEquals(other, rows(second).single().item.packageName)
        second.dismiss()

        importCandidate()
        val imported = openMenu(panel)
        assertEquals(listOf("标准动作甲", importedName), rows(imported).map { it.title })
        assertTrue(rows(imported).all { it.item.packageName == owner })
        val candidate = rows(imported).last()
        assertFalse(candidate.saved)
        assertEquals("用户导入 · 未验证", candidate.source)
        val rendered = texts(list(imported).adapter.getView(1, null, list(imported)))
        assertTrue(rendered.any { it.contains("未验证") && it.contains("长按添加") })
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        imported.dismiss()
        val unaffected = openMenu(panel, "示例乙", expected = 1)
        assertEquals("标准动作乙", rows(unaffected).single().title)
        assertFalse(rows(unaffected).any { it.title == importedName })
    }

    @Test fun importedCandidateIsNotASearchHitUntilSavedAndClickDispatchesOnlyItsBoundUri() {
        importCandidate()
        main { controller, panel ->
            assertTrue(rules().none { it.packageName == owner })
            panel.input.setText(importedName)
            await("unsaved candidate absent from actual local results") { texts(panel.results).contains("0 项匹配") }
            assertNull(savedHit(panel))
            panel.input.setText("示例")
            await("application cards restored") { action(panel, "示例甲，快捷入口") != null }
            val dialog = openMenu(panel)
            click(dialog, importedName)
            assertBoundImport(awaitLaunch(controller))
            assertFalse(dialog.isShowing)
            assertNull("no fallback or duplicate launch", shadowOf(controller.get()).nextStartedActivity)
            assertTrue("click does not promote candidates into saved routes", rules().none { it.packageName == owner })
            assertTrue(ImportedMenuLauncherShadow.launches.isEmpty())
        }
    }

    @Test fun slowPackageMetadataDoesNotBlockImportedPreviewOrAnotherStandardSource() {
        importCandidate()
        main { controller, panel ->
            val gate = ImportedMenuPackageManagerShadow.Gate().also { ImportedMenuPackageManagerShadow.gate = it }
            try {
                val dialog = openMenu(panel)
                await("package-scoped metadata query blocked") { gate.entered.count == 0L }
                assertEquals(1L, gate.release.count)
                // LauncherApps completes while the independent manifest metadata lane is blocked.
                assertEquals(listOf("标准动作甲", importedName), rows(dialog).map { it.title })
                assertNotNull(action(panel, "示例甲，快捷入口"))
                await("metadata deadline keeps independent results") {
                    texts(dialog.window!!.decorView).any { it.contains("超时") }
                }
                assertEquals(1L, gate.release.count)
                assertEquals(listOf("标准动作甲", importedName), rows(dialog).map { it.title })
                assertTrue(list(dialog).isEnabled)
                click(dialog, importedName)
                assertBoundImport(awaitLaunch(controller))
                assertEquals(1L, gate.release.count)
                assertTrue(rules().none { it.packageName == owner })
                assertNull(shadowOf(controller.get()).nextStartedActivity)
            } finally { gate.release.countDown() }
        }
    }

    @Test fun longPressPromotesTheImportedCandidateToOneSearchableRuleAcrossReentry() {
        importCandidate()
        var savedRule: NativeRouteStore.Rule? = null
        main { controller, panel ->
            val dialog = openMenu(panel)
            val originalGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
            longPress(dialog, importedName)
            await("candidate saved and Main reload started") {
                rules().any { it.packageName == owner && it.urlTemplate == importedUri } && !dialog.isShowing
            }
            savedRule = rules().single { it.packageName == owner }
            assertEquals(importedUri, savedRule.urlTemplate)
            assertEquals("deepLink", savedRule.actionType)
            assertTrue(savedRule.enabled)
            assertNull("long press must not execute", shadowOf(controller.get()).nextStartedActivity)
            await("Main rereads saved rules") {
                currentPresentation(controller.get(), "示例", originalGeneration) && action(panel, "示例甲，快捷入口") != null
            }
            val again = openMenu(panel)
            assertTrue(rows(again).single { it.title == importedName }.saved)
            assertEquals(1, rows(again).count { it.title == importedName })
            longPress(again, importedName)
            drainActions()
            assertEquals(savedRule, rules().single { it.packageName == owner })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            again.dismiss()
            for (query in listOf(importedName, "importalpha")) {
                val previousGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
                panel.input.setText(query)
                await("saved entry matches $query in fresh results") {
                    currentPresentation(controller.get(), query, previousGeneration) && savedHit(panel) != null
                }
            }
        }
        main { controller, panel ->
            val previousGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
            panel.input.setText(importedName)
            await("saved import searchable after a new Main") {
                currentPresentation(controller.get(), importedName, previousGeneration) && savedHit(panel) != null
            }
            assertEquals(savedRule, rules().single { it.packageName == owner })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    private fun awaitLaunch(controller: ActivityController<SearchMainActivity>): Intent {
        var launch: Intent? = null
        await("package-bound imported handoff") {
            if (launch == null) launch = shadowOf(controller.get()).nextStartedActivity
            launch != null
        }
        return requireNotNull(launch)
    }

    private fun assertBoundImport(target: Intent) {
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(owner, target.`package`)
        assertEquals(importedUri, target.dataString)
        assertNull(target.component)
        assertFalse(target.hasExtra(android.app.SearchManager.QUERY))
    }
}

/** Only the imported fixed URI resolves; no brand-specific function is synthesized. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class ImportedMenuPackageManagerShadow : ShadowApplicationPackageManager() {
    private val owner = "org.example.importalpha"
    private fun info(owner: String, title: String, activity: String = "Main") = ResolveInfo().apply {
        nonLocalizedLabel = title
        activityInfo = ActivityInfo().apply {
            packageName = owner; name = "$owner.$activity"; enabled = true; exported = true; nonLocalizedLabel = title
            applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = title }
        }
    }
    private fun handles(intent: Intent): Boolean = intent.action == Intent.ACTION_VIEW && intent.`package` == owner &&
        intent.dataString == "samplealpha://feature/open?mode=reader"

    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            if (intent.`package` == owner && (flags and PackageManager.GET_META_DATA) != 0) gate?.waitForRelease()
            return listOf(owner to "示例甲", "org.example.importbeta" to "示例乙")
                .filter { intent.`package` == null || intent.`package` == it.first }
                .map { (owner, label) -> info(owner, label) }.toMutableList()
        }
        if (handles(intent)) return mutableListOf(info(owner, "示例甲", "FunctionEntry"))
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())

    @Implementation override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? =
        if (handles(intent)) info(owner, "示例甲", "FunctionEntry") else super.resolveActivity(intent, flags)

    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun waitForRelease() {
            entered.countDown()
            // Model a non-cooperative PM call; teardown always releases it.
            while (release.count != 0L) try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
        }
    }
    companion object {
        @Volatile var gate: Gate? = null
        @JvmStatic @Resetter fun resetGate() { gate?.release?.countDown(); gate = null }
    }
}

@Implements(LauncherApps::class)
class ImportedMenuLauncherShadow : ShadowLauncherApps() {
    @Implementation override fun startShortcut(packageName: String, id: String, bounds: Rect?, options: Bundle?, user: UserHandle) {
        launches += packageName to id
    }
    companion object {
        val launches = mutableListOf<Pair<String, String>>()
        @JvmStatic @Resetter fun resetLaunches() { launches.clear() }
    }
}
