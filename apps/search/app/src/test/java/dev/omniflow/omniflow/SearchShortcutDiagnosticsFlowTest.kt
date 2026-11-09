package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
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
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.UserHandle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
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

/** Real Main/menu/directory views and Clipboard, with actual published ShortcutInfo fixtures.
 * The host gate is controlled; this does not establish compatibility with a device's role controller. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [ShortcutDiagnosticsLauncherShadow::class, ShortcutDiagnosticsPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchShortcutDiagnosticsFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "org.example.diagnosticsalpha"
    private val other = "org.example.diagnosticsbeta"
    private val launcherShadow get() = Shadow.extract<ShortcutDiagnosticsLauncherShadow>(
        app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
    private var panelForFailure: FloatingSearchPanel? = null
    private lateinit var originalRules: List<NativeRouteStore.Rule>

    @Before fun prepare() {
        ShortcutDiagnosticsLauncherShadow.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        originalRules = background { NativeRouteStore.loadAll(app) }
        launcherShadow.setHasShortcutHostPermission(true)
        fun shortcut(pkg: String, id: String, label: String) = ShortcutInfo.Builder(object : ContextWrapper(app) {
            override fun getPackageName() = pkg
        }, id).setShortLabel(label).setActivity(ComponentName(pkg, "$pkg.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(pkg, "$pkg.Target"))).build()
        launcherShadow.addDynamicShortcut(shortcut(owner, "alpha", "甲标准动作"))
        launcherShadow.addDynamicShortcut(shortcut(other, "beta", "乙标准动作"))
        // Isolate real ICU's first initialization from interaction/deadline behavior.
        background(30) { listOf("诊断甲", "诊断乙", "甲标准动作", "乙标准动作").forEach { NativeLocalSearch.reading(it) } }
    }

    @After fun cleanup() {
        ShortcutDiagnosticsLauncherShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text(view: View) = views(view).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
    private fun text(dialog: AlertDialog) = text(dialog.window!!.decorView)
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        val menu = ShadowAlertDialog.getLatestAlertDialog()?.let(::text)
        val main = panelForFailure?.let { text(it.results).take(1800) }
        fail("Timed out: $note; menu=$menu; main=$main; calls=${ShortcutDiagnosticsLauncherShadow.queries}")
    }
    private fun <T> background(timeoutSeconds: Long = 5, block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-shortcut-diagnostics-setup").apply { isDaemon = true }.start()
        return task.get(timeoutSeconds, TimeUnit.SECONDS)
    }
    private fun action(panel: FloatingSearchPanel, title: String) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString() == "$title，快捷入口"
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            panelForFailure = panel
            await("Main configuration") { "来源与快捷入口" in text(panel.results) }
            panel.input.setText("诊断")
            await("both application cards") { action(panel, "诊断甲") != null && action(panel, "诊断乙") != null }
            block(controller, panel)
        } finally {
            ShortcutDiagnosticsLauncherShadow.gate?.release?.countDown()
            controller.pause().stop().destroy()
            panelForFailure = null
        }
    }
    private fun openMenu(panel: FloatingSearchPanel, title: String = "诊断甲"): AlertDialog {
        assertTrue(requireNotNull(action(panel, title)).performClick())
        return requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).also { assertTrue(it.isShowing) }
    }
    private fun diagnostics(dialog: AlertDialog) {
        assertEquals("读取诊断", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
        assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(dialog.isShowing)
        assertEquals("返回入口", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
    }
    private fun reread(dialog: AlertDialog) {
        assertEquals("重新读取", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Refreshing must retain the same dialog", dialog.isShowing)
        assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
    }
    private fun copy(dialog: AlertDialog): String {
        val button = views(dialog.window!!.decorView).filterIsInstance<Button>().single { it.text.toString() == "复制诊断" }
        assertTrue(button.isShown)
        assertTrue(button.performClick())
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = requireNotNull(clipboard.primaryClip)
        assertEquals(1, clip.itemCount)
        return clip.getItemAt(0).coerceToText(app).toString()
    }
    private fun rows(dialog: AlertDialog) = views(dialog.window!!.decorView).filterIsInstance<ListView>()
        .single().let { list -> (0 until (list.adapter?.count ?: 0)).map { list.adapter.getItem(it) as SearchAppShortcuts.Row } }
    private fun unavailableReadFinished(dialog: AlertDialog): Boolean {
        val value = text(dialog)
        // The independent source deadline or the dialog's overall deadline may win.
        // Neither may fabricate an empty platform response or accept the old callback.
        return "整体读取超时" in value || ("标准来源仍待完成：false" in value &&
            ("系统状态：timeout" in value || "系统状态：busy" in value))
    }
    private fun noSideEffects(activity: Activity) {
        assertTrue(ShortcutDiagnosticsLauncherShadow.launches.isEmpty())
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(background { NativeSystemShortcutStore.load(app) }.isEmpty())
        assertTrue(background { NativeStaticShortcutStore.load(app) }.isEmpty())
        assertTrue(background { NativePickedShortcutStore.load(app) }.isEmpty())
        assertEquals(originalRules, background { NativeRouteStore.loadAll(app) })
    }

    @Test fun deniedMenuExplainsNoQueryAndCopiesDiagnosticsThenRefreshesPermissionInPlace() {
        launcherShadow.setHasShortcutHostPermission(false)
        main { controller, panel ->
            val dialog = openMenu(panel)
            await("denied host and completed static read") { "尚未查询" in text(dialog) && "正在读取" !in text(dialog) }
            assertFalse(text(dialog).contains("系统返回 0"))
            assertFalse("Host denial must not call getShortcuts", ShortcutDiagnosticsLauncherShadow.queries.contains(owner))
            diagnostics(dialog)
            val denied = copy(dialog)
            assertTrue(denied.contains("host_permission_required"))
            assertTrue(denied.contains("系统返回数量未知"))
            assertFalse(denied.contains("系统返回 0"))
            noSideEffects(controller.get())

            launcherShadow.setHasShortcutHostPermission(true)
            reread(dialog)
            await("new host grant actually queries and supplies one row") {
                ShortcutDiagnosticsLauncherShadow.queries.contains(owner) && rows(dialog).size == 1 &&
                    "系统状态：available" in text(dialog)
            }
            assertTrue(dialog.isShowing)
            val granted = copy(dialog)
            assertTrue(granted.contains("系统返回 1"))
            assertFalse(granted.contains("host_permission_required"))
            assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("读取诊断", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
            assertEquals(listOf("甲标准动作"), rows(dialog).map { it.title })
            noSideEffects(controller.get())
        }
    }

    @Test fun refreshedDiagnosticsRejectAnOlderBlockedPlatformRead() = main { controller, panel ->
        val gate = ShortcutDiagnosticsLauncherShadow.Gate(owner).also { ShortcutDiagnosticsLauncherShadow.gate = it }
        val dialog = openMenu(panel)
        await("old package query entered") { gate.entered.count == 0L }
        diagnostics(dialog)
        reread(dialog)
        await("refresh finishes with its own unavailable source snapshot") { unavailableReadFinished(dialog) }
        val current = copy(dialog)
        assertTrue(rows(dialog).isEmpty())
        gate.release.countDown()
        await("old platform call returned") { gate.returned.count == 0L }
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(8) }
        assertEquals("Old completion must not replace the newer diagnostic snapshot", current, copy(dialog))
        assertTrue(rows(dialog).isEmpty())
        launcherShadow.setHasShortcutHostPermission(false)
        reread(dialog)
        await("another explicit read sees revocation") { "host_permission_required" in text(dialog) }
        assertTrue(dialog.isShowing)
        assertFalse(copy(dialog).contains("系统返回 0"))
        noSideEffects(controller.get())
    }

    @Test fun closingBlockedDiagnosticsCannotOverwriteAnotherAppsMenu() = main { controller, panel ->
        val gate = ShortcutDiagnosticsLauncherShadow.Gate(owner).also { ShortcutDiagnosticsLauncherShadow.gate = it }
        val old = openMenu(panel)
        await("old menu platform call entered") { gate.entered.count == 0L }
        diagnostics(old)
        assertTrue(old.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(old.isShowing)
        val latest = openMenu(panel, "诊断乙")
        diagnostics(latest)
        await("second menu source state") { unavailableReadFinished(latest) }
        gate.release.countDown()
        await("closed menu call returned") { gate.returned.count == 0L }
        reread(latest)
        await("second app fresh row") { rows(latest).singleOrNull()?.item?.packageName == other && "系统状态：available" in text(latest) }
        val report = copy(latest)
        assertTrue(report.contains("目标应用：$other"))
        assertFalse(report.contains(owner))
        assertFalse(old.isShowing)
        assertEquals(listOf("乙标准动作"), rows(latest).map { it.title })
        noSideEffects(controller.get())
    }

    @Test fun globalDirectoryIsOpaqueAndDistinguishesDeniedHostFromZeroReturned() {
        launcherShadow.setHasShortcutHostPermission(false)
        val controller = Robolectric.buildActivity(SearchShortcutsActivity::class.java).setup()
        try {
            val activity = controller.get()
            await("global directory denied diagnostic") { "host_permission_required" in text(activity.window.decorView) }
            val rendered = text(activity.window.decorView)
            assertTrue(rendered.contains("尚未查询"))
            assertFalse(rendered.contains("系统返回 0"))
            assertTrue("No global platform read is permitted", ShortcutDiagnosticsLauncherShadow.queries.isEmpty())
            val attributes = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
            try { assertFalse(attributes.getBoolean(0, true)) } finally { attributes.recycle() }
            @Suppress("DEPRECATION")
            assertEquals("The actual window background must hide the preceding permission page",
                PixelFormat.OPAQUE, requireNotNull(activity.window.decorView.background).opacity)
            assertFalse(activity.isFinishing)
            noSideEffects(activity)
        } finally { controller.pause().stop().destroy() }
    }
}

@Implements(LauncherApps::class)
class ShortcutDiagnosticsLauncherShadow : ShadowLauncherApps() {
    @Implementation override fun getShortcuts(query: LauncherApps.ShortcutQuery, user: UserHandle): MutableList<ShortcutInfo> {
        val owner = ReflectionHelpers.getField<String?>(query, "mPackage")
        queries += owner ?: "*"
        val result = super.getShortcuts(query, user).orEmpty().toMutableList()
        gate?.takeIf { owner == it.owner && it.claimed.compareAndSet(false, true) }?.let {
            try { it.waitForRelease() } finally { it.returned.countDown() }
        }
        return result
    }
    @Implementation override fun startShortcut(packageName: String, id: String, bounds: Rect?, options: Bundle?, user: UserHandle) {
        launches += packageName to id
    }
    class Gate(val owner: String) {
        val claimed = AtomicBoolean()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        fun waitForRelease() {
            entered.countDown()
            while (release.count != 0L) try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
        }
    }
    companion object {
        val queries = ConcurrentLinkedQueue<String>()
        val launches = ConcurrentLinkedQueue<Pair<String, String>>()
        @Volatile var gate: Gate? = null
        @JvmStatic @Resetter fun resetState() { gate?.release?.countDown(); gate = null; queries.clear(); launches.clear() }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class ShortcutDiagnosticsPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            return listOf("org.example.diagnosticsalpha" to "诊断甲", "org.example.diagnosticsbeta" to "诊断乙")
                .filter { intent.`package` == null || intent.`package` == it.first }.map { (owner, label) ->
                    ResolveInfo().apply {
                        nonLocalizedLabel = label
                        activityInfo = ActivityInfo().apply {
                            packageName = owner; name = "$owner.Main"; enabled = true; exported = true; nonLocalizedLabel = label
                            applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = label }
                        }
                    }
                }.toMutableList()
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
}
