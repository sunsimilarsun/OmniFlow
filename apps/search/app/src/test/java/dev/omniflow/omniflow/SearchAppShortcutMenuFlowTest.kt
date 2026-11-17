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
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.After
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

/** Uses actual ShortcutInfo objects and Robolectric's LauncherApps shortcut store.
 * Only the final platform launch is recorded; no third-party app is exercised.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [ShortcutMenuLauncherShadow::class, ShortcutMenuPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAppShortcutMenuFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.shortcutmenu"
    private val other = "org.example.othermenu"
    private val launcher get() = app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    private val launcherShadow get() = Shadow.extract<ShortcutMenuLauncherShadow>(launcher)

    @Before fun prepare() {
        ShortcutMenuLauncherShadow.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        launcherShadow.setHasShortcutHostPermission(true)
        fun shortcut(pkg: String, id: String, title: String) = ShortcutInfo.Builder(object : ContextWrapper(app) {
            override fun getPackageName() = pkg
        }, id).setShortLabel(title).setActivity(ComponentName(pkg, "$pkg.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(pkg, "$pkg.Target"))).build()
        launcherShadow.addDynamicShortcut(shortcut(owner, "scan", "扫一扫"))
        launcherShadow.addDynamicShortcut(shortcut(other, "other", "其他动作"))
    }

    @After fun release() { ShortcutMenuLauncherShadow.resetState(); NativeLocalSearch.invalidateCaches() }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun texts(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun await(note: String, diagnostics: (() -> String)? = null, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        val details = diagnostics?.let { inspect ->
            runCatching(inspect).getOrElse { "diagnostics failed: ${it.javaClass.simpleName}: ${it.message}" }
        }
        fail("Timed out: $note" + if (details == null) "" else "; $details")
    }
    private fun <T> background(block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-shortcut-menu-setup").apply { isDaemon = true }.start()
        return task.get(5, TimeUnit.SECONDS)
    }
    private fun saved() = background { NativeSystemShortcutStore.load(app) }
    private fun drainActions() {
        // Visibility revalidation can post another prepare task through the main looper.
        repeat(3) {
            requireNotNull(SearchAsyncWorker.submit {}).get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
    private fun action(panel: FloatingSearchPanel, description: String) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString() == description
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
            await("Main configuration") { texts(panel.results).contains("来源与快捷入口") }
            panel.input.setText("示例")
            await("application cards") { action(panel, "示例应用，快捷入口") != null }
            block(controller, panel)
        } finally {
            ShortcutMenuLauncherShadow.gate?.release?.countDown()
            controller.pause().stop().destroy()
        }
    }
    private fun openMenu(panel: FloatingSearchPanel, label: String = "示例应用", ready: Boolean = true): AlertDialog {
        assertTrue(requireNotNull(action(panel, "$label，快捷入口")).performClick())
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(dialog.isShowing)
        if (ready) await("package shortcuts loaded", diagnostics = { menuDiagnostics(panel, dialog) }) {
            list(dialog).adapter?.count == 1 && list(dialog).isEnabled
        }
        return dialog
    }
    private fun menuDiagnostics(panel: FloatingSearchPanel, dialog: AlertDialog): String {
        fun field(target: Any?, name: String): Any? = if (target == null) null else
            runCatching { ReflectionHelpers.getField<Any?>(target, name) }
                .getOrElse { "<${it.javaClass.simpleName}>" }
        val activity = generateSequence(panel.context) { context ->
            (context as? ContextWrapper)?.baseContext?.takeIf { it !== context }
        }.take(8).filterIsInstance<SearchMainActivity>().firstOrNull()
        val menu = field(activity, "appShortcutMenu")
        val rows = dialog.window?.decorView?.let { views(it).filterIsInstance<ListView>().singleOrNull() }
        val cancellation = field(menu, "cancellation") as? android.os.CancellationSignal
        return listOf(
            "dialog.isShowing=${dialog.isShowing}",
            "dialog.text=${dialog.window?.decorView?.let(::texts)}",
            "rows.count=${rows?.adapter?.count}",
            "rows.enabled=${rows?.isEnabled}",
            "rows.visibility=${rows?.visibility}",
            "query=${panel.input.text}",
            "generation=${field(activity, "requestGeneration")}",
            "presentationComplete=${field(activity, "presentationComplete")}",
            "resumedForInput=${field(activity, "resumedForInput")}",
            "appShortcutMenu.present=${menu != null}",
            "appShortcutMenu.sameDialog=${field(menu, "dialog") === dialog}",
            "directoryRefreshPending=${field(activity, "directoryRefreshPending")}",
            "permissionRefreshPending=${field(activity, "permissionRefreshPending")}",
            "menu.active=${field(menu, "active")}",
            "menu.loadProblem=${field(menu, "loadProblem")}",
            "menu.rows=${(field(menu, "rows") as? List<*>)?.size}",
            "menu.saving=${field(menu, "saving")}",
            "menu.opening=${field(menu, "opening")}",
            "menu.cancellation.isCanceled=${cancellation?.isCanceled}",
            "fixtureGate.entered=${ShortcutMenuLauncherShadow.gate?.entered?.count}",
            "fixtureGate.release=${ShortcutMenuLauncherShadow.gate?.release?.count}"
        ).joinToString(", ")
    }
    private fun list(dialog: AlertDialog) = views(dialog.window!!.decorView).filterIsInstance<ListView>().single()
    private fun click(dialog: AlertDialog, position: Int = 0) {
        val list = list(dialog)
        list.performItemClick(list.adapter.getView(position, null, list), position, list.adapter.getItemId(position))
    }
    private fun longPress(dialog: AlertDialog) {
        val list = list(dialog)
        assertTrue(list.onItemLongClickListener!!.onItemLongClick(list,
            list.adapter.getView(0, null, list), 0, list.adapter.getItemId(0)))
    }

    @Test fun appButtonListsOnlyItsPublishedShortcutAndClickExecutesWithoutSaving() = main { controller, panel ->
        val dialog = openMenu(panel)
        val row = list(dialog).adapter.getItem(0) as SearchAppShortcuts.Row
        assertEquals(owner, row.item.packageName)
        assertEquals("扫一扫", row.title)
        assertFalse(texts(dialog.window!!.decorView).any { it.contains("授权") || it.contains("开启权限") })
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        assertTrue(saved().isEmpty())
        click(dialog)
        await("single shortcut launch") { ShortcutMenuLauncherShadow.launches.size == 1 }
        assertEquals(owner to "scan", ShortcutMenuLauncherShadow.launches.single())
        assertTrue(saved().isEmpty())
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        // App long press opens the unified editor; shortcut click still executes without saving.
        val appRow = views(panel.results).first { it.isLongClickable &&
            it.contentDescription?.toString()?.startsWith("示例应用，应用") == true }
        assertTrue(appRow.performLongClick())
        val settings = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
        assertEquals(SearchAppearanceEditorActivity::class.java.name, settings.component?.className)
        assertEquals("app:$owner", settings.getStringExtra("target_key"))
        assertEquals(owner, settings.getStringExtra("target_owner"))
        assertTrue(saved().isEmpty())
    }

    @Test fun longPressPersistsOnceRefreshesMainAndRemainsSearchableAfterReentry() {
        main { controller, panel ->
            val dialog = openMenu(panel)
            val originalGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
            longPress(dialog)
            await("saved and dialog closed by Main refresh") { saved().size == 1 && !dialog.isShowing }
            assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
            await("application cards refreshed") {
                currentPresentation(controller.get(), "示例", originalGeneration) && action(panel, "示例应用，快捷入口") != null
            }
            val again = openMenu(panel)
            assertTrue((list(again).adapter.getItem(0) as SearchAppShortcuts.Row).saved)
            longPress(again)
            drainActions()
            assertEquals(1, saved().size)
            assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
            again.dismiss()
            // Remove live discovery eligibility to prove the new saved snapshot supplies the hit.
            launcherShadow.setHasShortcutHostPermission(false)
            NativeShortcutSearch.invalidate()
            panel.input.setText("扫一扫")
            await("freshly saved reference in Main") { texts(panel.results).any { it.contains("已保存系统入口") } }
        }
        main { _, panel ->
            panel.input.setText("扫一扫")
            await("persisted reference after a new Main activity") { texts(panel.results).any { it.contains("已保存系统入口") } }
            assertEquals(listOf(NativeSystemShortcutStore.Ref(owner, "scan", "扫一扫")), saved())
        }
    }

    @Test fun canceledSlowPackageLoadCannotOverwriteTheNextAppsMenuOrBlockLocalResults() = main { _, panel ->
        val gate = ShortcutMenuLauncherShadow.Gate().also { ShortcutMenuLauncherShadow.gate = it }
        val first = openMenu(panel, ready = false)
        await("only package menu read is blocked") { gate.entered.count == 0L }
        assertNotNull(action(panel, "示例应用，快捷入口"))
        first.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(first.isShowing)
        val second = openMenu(panel, "示例其他", ready = false)
        gate.release.countDown()
        await("new app menu wins") { list(second).adapter?.count == 1 }
        val row = list(second).adapter.getItem(0) as SearchAppShortcuts.Row
        assertEquals(other, row.item.packageName)
        assertEquals("其他动作", row.title)
        assertFalse(first.isShowing)
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        assertTrue(saved().isEmpty())
    }

    @Test fun queryChangesAndPauseRejectOldMenuClicksAndLongPresses() = main { controller, panel ->
        val stale = openMenu(panel)
        val originalGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
        panel.input.setText("示例应用")
        assertFalse(stale.isShowing)
        click(stale); longPress(stale); drainActions()
        assertTrue(saved().isEmpty())
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        await("new query app card") {
            currentPresentation(controller.get(), "示例应用", originalGeneration) && action(panel, "示例应用，快捷入口") != null
        }
        val paused = openMenu(panel)
        controller.pause()
        assertFalse(paused.isShowing)
        click(paused); longPress(paused); drainActions()
        assertTrue(saved().isEmpty())
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        controller.resume()
    }

    @Test fun hidingTheAppBlocksOpenAndSaveFromAnOldMenu() = main { _, panel ->
        val hidden = openMenu(panel)
        val choice = SearchPersonalPolicy.AppChoice(owner, "示例应用", hidden = true, hideShortcuts = true)
        background { SearchAppChoices.update(app, null, choice) }
        click(hidden); drainActions()
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        longPress(hidden); drainActions()
        assertTrue(saved().isEmpty())
        hidden.dismiss()
    }

    @Test fun revokingShortcutAccessBlocksOpenAndSaveFromAnOldMenu() = main { _, panel ->
        val revoked = openMenu(panel)
        launcherShadow.setHasShortcutHostPermission(false)
        click(revoked); drainActions()
        assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
        longPress(revoked); drainActions()
        assertTrue(saved().isEmpty())
    }

    @Test fun configuredInputPromptClosesWithParentQueryAndPauseAndRejectsOldSubmit() {
        val rule = NativeRouteStore.Rule("menu_prompt", "带参数入口", "menu_prompt",
            "shortcutdemo://open?q={query}", "specifiedApp", actionType = "deepLink",
            packageName = owner, entryType = "browsable")
        background { NativeRouteStore.save(app, NativeRouteStore.defaults() + rule) }
        main { controller, panel ->
            fun openPrompt(): Pair<AlertDialog, AlertDialog> {
                val menu = openMenu(panel, ready = false)
                await("configured menu entry loaded") { list(menu).adapter?.count == 2 }
                val rows = list(menu).adapter
                val position = (0 until rows.count).single {
                    (rows.getItem(it) as SearchAppShortcuts.Row).item.routeRuleId == rule.id
                }
                click(menu, position)
                await("configured keyword prompt") {
                    ShadowAlertDialog.getLatestAlertDialog()?.let { it !== menu && it.isShowing } == true
                }
                return menu to requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            }
            fun rejected(prompt: AlertDialog) {
                assertFalse(prompt.isShowing)
                views(prompt.window!!.decorView).filterIsInstance<EditText>().single().setText("旧关键词")
                prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                drainActions()
                assertNull(shadowOf(controller.get()).nextStartedActivity)
                assertTrue(ShortcutMenuLauncherShadow.launches.isEmpty())
            }
            val (oldMenu, oldPrompt) = openPrompt()
            val originalGeneration = ReflectionHelpers.getField<Long>(controller.get(), "requestGeneration")
            panel.input.setText("示例应用")
            assertFalse(oldMenu.isShowing)
            rejected(oldPrompt)
            await("new application card after query") {
                currentPresentation(controller.get(), "示例应用", originalGeneration) && action(panel, "示例应用，快捷入口") != null
            }
            val (pausedMenu, pausedPrompt) = openPrompt()
            controller.pause()
            assertFalse(pausedMenu.isShowing)
            rejected(pausedPrompt)
            controller.resume()
        }
    }
}

@Implements(LauncherApps::class)
class ShortcutMenuLauncherShadow : ShadowLauncherApps() {
    @Implementation override fun getShortcuts(query: LauncherApps.ShortcutQuery, user: UserHandle): MutableList<ShortcutInfo> {
        val pkg = ReflectionHelpers.getField<String?>(query, "mPackage")
        if (pkg == "org.example.shortcutmenu") gate?.waitForRelease()
        return super.getShortcuts(query, user).orEmpty().toMutableList()
    }
    @Implementation override fun startShortcut(packageName: String, id: String, bounds: Rect?, options: Bundle?, user: UserHandle) {
        launches += packageName to id
    }
    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun waitForRelease() {
            entered.countDown()
            while (release.count != 0L) try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
        }
    }
    companion object {
        val launches = mutableListOf<Pair<String, String>>()
        @Volatile var gate: Gate? = null
        @JvmStatic @Resetter fun resetState() { gate?.release?.countDown(); gate = null; launches.clear() }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class ShortcutMenuPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            return listOf("org.example.shortcutmenu" to "示例应用", "org.example.othermenu" to "示例其他")
                .filter { intent.`package` == null || intent.`package` == it.first }.map { (owner, title) ->
                    ResolveInfo().apply {
                        nonLocalizedLabel = title
                        activityInfo = ActivityInfo().apply {
                            packageName = owner; name = "$owner.Main"; enabled = true; exported = true; nonLocalizedLabel = title
                            applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = title }
                        }
                    }
                }.toMutableList()
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
}
