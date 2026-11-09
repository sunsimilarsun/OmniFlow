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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

/** Actual foreground lifecycle, permission monitor, queries and menu mutation callbacks.
 * Published shortcuts are fixtures; no external application or Android role controller is run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [PermissionReturnLauncherShadow::class, PermissionReturnPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPermissionReturnFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.permissionreturn"
    private val title = "回流示例"
    private val shortcutTitle = "回流动作"
    private var diagnosticView: View? = null
    private val launcherShadow get() = Shadow.extract<PermissionReturnLauncherShadow>(
        app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)

    @Before fun prepare() {
        PermissionReturnLauncherShadow.resetState()
        PermissionReturnPackageManagerShadow.launcherQueries.set(0)
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        val publisher = object : ContextWrapper(app) { override fun getPackageName() = owner }
        launcherShadow.addDynamicShortcut(ShortcutInfo.Builder(publisher, "action")
            .setShortLabel(shortcutTitle).setActivity(ComponentName(owner, "$owner.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.Target"))).build())
        setHost(false)
        background(30) { listOf(title, shortcutTitle).forEach { NativeLocalSearch.reading(it) } }
    }
    @After fun cleanup() { PermissionReturnLauncherShadow.resetState(); NativeLocalSearch.invalidateCaches() }
    private fun setHost(granted: Boolean) {
        PermissionReturnLauncherShadow.host = granted
        launcherShadow.setHasShortcutHostPermission(granted)
    }
    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text(view: View) = views(view).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
    private fun await(note: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note; ui=${diagnosticView?.let(::text)}; queries=${PermissionReturnLauncherShadow.queries}")
    }
    private fun <T> background(seconds: Long = 5, block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-permission-return").apply { isDaemon = true }.start()
        return task.get(seconds, TimeUnit.SECONDS)
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            diagnosticView = panel.results
            await("Main configuration") { "来源与快捷入口" in text(panel.results) }
            panel.input.setText("回流")
            await("application card") { appAction(panel) != null }
            block(controller, panel)
        } finally {
            PermissionReturnLauncherShadow.gate?.release?.countDown()
            controller.pause().stop().destroy()
            diagnosticView = null
        }
    }
    private fun appAction(panel: FloatingSearchPanel) = views(panel.results).firstOrNull {
        it.isClickable && it.isEnabled && it.contentDescription?.toString() == "$title，快捷入口"
    }
    private fun shortcutHit(panel: FloatingSearchPanel) = views(panel.results).any {
        it.isClickable && it.isEnabled && it.contentDescription?.toString()?.startsWith("$shortcutTitle，") == true
    }
    private fun querySettled(panel: FloatingSearchPanel): Boolean {
        val shown = ReflectionHelpers.getField<Any?>(panel.context, "lastPresented") ?: return false
        val batch = ReflectionHelpers.getField<Any>(shown, "batch")
        return ReflectionHelpers.getField<List<String>>(batch, "pendingSources").isEmpty()
    }
    private fun initialDenied(panel: FloatingSearchPanel) = await("completed denied source") {
        PermissionReturnLauncherShadow.monitorReads.get() > 0 && querySettled(panel) && !shortcutHit(panel)
    }
    private fun openMenu(panel: FloatingSearchPanel): AlertDialog {
        assertTrue(requireNotNull(appAction(panel)).performClick())
        return requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).also { diagnosticView = it.window!!.decorView }
    }
    private fun list(menu: AlertDialog) = views(menu.window!!.decorView).filterIsInstance<ListView>().single()
    private fun menuRows(menu: AlertDialog) = list(menu).adapter?.count ?: 0
    private fun announceAndObserve() {
        val before = PermissionReturnLauncherShadow.monitorReads.get()
        SearchPermissionStateMonitor.announceAssistantChange(app)
        await("foreground observer performs a real state read") { PermissionReturnLauncherShadow.monitorReads.get() > before }
    }
    private fun globalQueries() = PermissionReturnLauncherShadow.queries.count { it == "*" }

    @Test fun returningFromSettingsKeepsQueryAndUsesOneFreshSystemReadWithoutReenumeratingApps() = main { controller, panel ->
        initialDenied(panel)
        val appScans = PermissionReturnPackageManagerShadow.launcherQueries.get()
        controller.pause().stop()
        setHost(true)
        controller.restart().start().resume().visible()
        await("resume loads newly accessible shortcut") { shortcutHit(panel) && querySettled(panel) }
        assertEquals("回流", panel.input.text.toString())
        assertEquals(1, globalQueries())
        assertEquals(appScans, PermissionReturnPackageManagerShadow.launcherQueries.get())
        val queries = globalQueries()
        announceAndObserve() // An unchanged readiness notification is not another discovery request.
        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        assertEquals(queries, globalQueries())
        assertTrue(shortcutHit(panel))
    }

    @Test fun delayedGrantRefreshesOpenMenuAndDismissalRefreshesTheUnderlyingQuery() = main { controller, panel ->
        initialDenied(panel)
        val menu = openMenu(panel)
        await("menu denied snapshot") { "尚未查询" in text(menu.window!!.decorView) }
        setHost(true)
        announceAndObserve()
        await("same menu obtains granted shortcut automatically") { menu.isShowing && menuRows(menu) == 1 }
        assertSame(menu, ShadowAlertDialog.getLatestAlertDialog())
        assertEquals(0, globalQueries()) // Do not invalidate the menu's owning query/session token.
        assertTrue(menu.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        diagnosticView = panel.results
        await("closing refreshed menu applies deferred Main refresh") { shortcutHit(panel) && querySettled(panel) }
        assertEquals(1, globalQueries())
        assertTrue(PermissionReturnLauncherShadow.launches.isEmpty())
        assertTrue(background { NativeSystemShortcutStore.load(app) }.isEmpty())
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test fun firstMonitorReplyAfterDeniedQueryReconcilesInsteadOfWaitingForAnotherStateChange() {
        val gate = PermissionReturnLauncherShadow.Gate("search-permission-status")
            .also { PermissionReturnLauncherShadow.gate = it }
        main { _, panel ->
            await("initial permission monitor stalled independently") { gate.entered.count == 0L }
            await("query completes with denied host before monitor") { querySettled(panel) && !shortcutHit(panel) }
            setHost(true)
            gate.release.countDown()
            await("first observed grant reconciles completed old query") { shortcutHit(panel) && querySettled(panel) }
            assertEquals(1, globalQueries())
        }
    }

    @Test fun directoryRefreshesOnReturnAndLateGrantThenRemovesRevokedLiveRows() {
        val controller = Robolectric.buildActivity(SearchShortcutsActivity::class.java).setup()
        try {
            val activity = controller.get()
            diagnosticView = activity.window.decorView
            await("directory denied snapshot") { "host_permission_required" in text(diagnosticView!!) }
            controller.pause().stop().restart().start().resume().visible()
            await("directory checked again after permission-page return") { "host_permission_required" in text(diagnosticView!!) }
            setHost(true)
            announceAndObserve()
            await("late host grant automatically updates directory") { shortcutTitle in text(diagnosticView!!) }
            assertEquals(1, globalQueries())
            val count = globalQueries()
            announceAndObserve()
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
            assertEquals(count, globalQueries())
            setHost(false)
            announceAndObserve()
            await("revocation removes live directory row") {
                "host_permission_required" in text(diagnosticView!!) && shortcutTitle !in text(diagnosticView!!)
            }
            assertTrue(PermissionReturnLauncherShadow.launches.isEmpty())
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy(); diagnosticView = null }
    }

    @Test fun permissionRefreshWaitsForPendingOpenThenRecoversWithoutLaunching() = pendingAction(save = false)

    @Test fun permissionRefreshWaitsForPendingSaveThenRecoversWithoutWriting() = pendingAction(save = true)

    private fun pendingAction(save: Boolean) {
        setHost(true)
        main { controller, panel ->
            await("granted initial query and permission baseline") { shortcutHit(panel) && querySettled(panel) &&
                PermissionReturnLauncherShadow.monitorReads.get() > 0 }
            val menu = openMenu(panel)
            await("one menu row") { menuRows(menu) == 1 }
            val gate = PermissionReturnLauncherShadow.Gate("omniflow-search-action")
                .also { PermissionReturnLauncherShadow.gate = it }
            val list = list(menu)
            val row = list.adapter.getView(0, null, list)
            if (save) assertTrue(list.onItemLongClickListener!!.onItemLongClick(list, row, 0, 0))
            else assertTrue(list.performItemClick(row, 0, 0))
            await("selected action revalidation waits in background") { gate.entered.count == 0L }
            assertFalse(menu.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            setHost(false)
            announceAndObserve()
            assertTrue(menu.isShowing)
            assertFalse("Automatic refresh must not overlap a pending action", menu.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            gate.release.countDown()
            await("failed action releases pending permission refresh") {
                menu.isShowing && menu.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled && menuRows(menu) == 0 &&
                    "尚未查询" in text(menu.window!!.decorView)
            }
            assertTrue(PermissionReturnLauncherShadow.launches.isEmpty())
            assertTrue(background { NativeSystemShortcutStore.load(app) }.isEmpty())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            menu.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            diagnosticView = panel.results
            await("dismissal still applies pending Main revoke") { querySettled(panel) && !shortcutHit(panel) }
        }
    }
}

@Implements(LauncherApps::class)
class PermissionReturnLauncherShadow : ShadowLauncherApps() {
    @Implementation override fun hasShortcutHostPermission(): Boolean {
        val thread = Thread.currentThread().name
        if (thread == "search-permission-status") monitorReads.incrementAndGet()
        gate?.takeIf { thread == it.threadName && it.claimed.compareAndSet(false, true) }?.waitForRelease()
        return host
    }
    @Implementation override fun getShortcuts(query: LauncherApps.ShortcutQuery, user: UserHandle): MutableList<ShortcutInfo> {
        queries += ReflectionHelpers.getField<String?>(query, "mPackage") ?: "*"
        return super.getShortcuts(query, user).orEmpty().toMutableList()
    }
    @Implementation override fun startShortcut(packageName: String, id: String, bounds: Rect?, options: Bundle?, user: UserHandle) {
        launches += packageName to id
    }
    class Gate(val threadName: String) {
        val claimed = AtomicBoolean()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun waitForRelease() {
            entered.countDown()
            while (release.count != 0L) try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
        }
    }
    companion object {
        @Volatile var host = false
        @Volatile var gate: Gate? = null
        val monitorReads = AtomicInteger()
        val queries = ConcurrentLinkedQueue<String>()
        val launches = ConcurrentLinkedQueue<Pair<String, String>>()
        @JvmStatic @Resetter fun resetState() {
            gate?.release?.countDown(); gate = null; host = false
            queries.clear(); launches.clear(); monitorReads.set(0)
        }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class PermissionReturnPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            if (intent.`package` == null) launcherQueries.incrementAndGet()
            val owner = "org.example.permissionreturn"
            if (intent.`package` != null && intent.`package` != owner) return mutableListOf()
            return mutableListOf(ResolveInfo().apply {
                nonLocalizedLabel = "回流示例"
                activityInfo = ActivityInfo().apply {
                    packageName = owner; name = "$owner.Main"; enabled = true; exported = true; nonLocalizedLabel = "回流示例"
                    applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = "回流示例" }
                }
            })
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
    companion object { val launcherQueries = AtomicInteger() }
}
