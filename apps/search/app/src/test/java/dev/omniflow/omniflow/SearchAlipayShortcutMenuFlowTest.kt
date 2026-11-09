package dev.omniflow.omniflow

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Looper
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

/** Actual Main/menu/store flow with a controlled Android resolver. No Alipay process is run;
 * package-bound handoff acceptance does not establish that a real payment/scan page works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [AlipayMenuPackageManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAlipayShortcutMenuFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "com.eg.android.AlipayGphone"
    private val scanUri = "alipays://platformapi/startapp?saId=10000007"
    private val payUri = "alipayqr://platformapi/startapp?saId=20000056"
    private var currentPanel: FloatingSearchPanel? = null

    @Before fun prepare() {
        AlipayMenuPackageManagerShadow.resetGate()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        val launcher = app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        Shadow.extract<ShadowLauncherApps>(launcher).setHasShortcutHostPermission(false)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        // These menu behavior tests do not measure cold ICU initialization. Use the real
        // transformer in bounded setup; Main still performs its actual lookup and matching.
        background(timeoutSeconds = 30) {
            NativeLocalSearch.reading("支付宝")
            NativeLocalSearch.reading("示例应用")
        }
    }

    @After fun clearCaches() { AlipayMenuPackageManagerShadow.resetGate(); NativeLocalSearch.invalidateCaches() }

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
        Thread(task, "test-alipay-menu-store").apply { isDaemon = true }.start()
        return task.get(timeoutSeconds, TimeUnit.SECONDS)
    }
    private fun rules() = background { NativeRouteStore.loadAll(app) }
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
        it.isEnabled && it.isClickable && it.contentDescription?.toString()?.startsWith("支付宝扫一扫，") == true
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            currentPanel = panel
            await("Main configuration") { texts(panel.results).contains("来源与快捷入口") }
            panel.input.setText("支付宝")
            await("Alipay application card") { action(panel, "支付宝，快捷入口") != null }
            block(controller, panel)
        } finally { currentPanel = null; controller.pause().stop().destroy() }
    }
    private fun list(dialog: AlertDialog) = views(dialog.window!!.decorView).filterIsInstance<ListView>().single()
    private fun rows(dialog: AlertDialog): List<SearchAppShortcuts.Row> {
        val adapter = list(dialog).adapter ?: return emptyList()
        return (0 until adapter.count).map { adapter.getItem(it) as SearchAppShortcuts.Row }
    }
    private fun openMenu(panel: FloatingSearchPanel, label: String = "支付宝", expected: Int = 2): AlertDialog {
        assertTrue(requireNotNull(action(panel, "$label，快捷入口")).performClick())
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        await("$label menu finished") {
            dialog.isShowing && if (expected == 0) texts(dialog.window!!.decorView).any { it.contains("未发现当前可用的快捷入口。") }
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

    @Test fun unsavedFunctionsAreListedWithoutShortcutHostAccessAndStayInsideTheirAppMenu() = main { controller, panel ->
        assertTrue(rules().none { it.packageName == owner })
        val dialog = openMenu(panel)
        assertEquals(setOf("支付宝扫一扫", "支付宝付款码"), rows(dialog).map { it.title }.toSet())
        assertTrue(rows(dialog).all { it.item.packageName == owner && !it.saved &&
            it.source == "内置方案 · 未验证（社区）" })
        val rendered = rows(dialog).indices.flatMap { index -> texts(list(dialog).adapter.getView(index, null, list(dialog))) }
        assertTrue(rendered.any { it.contains("未验证") && it.contains("长按添加") })
        assertFalse(views(dialog.window!!.decorView).filter { it.isClickable }.any {
            (it as? TextView)?.text?.toString()?.contains("授权") == true
        })
        assertTrue(rules().none { it.packageName == owner })
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        dialog.dismiss()
        panel.input.setText("示例应用")
        await("other app card") { action(panel, "示例应用，快捷入口") != null }
        val other = openMenu(panel, "示例应用", expected = 0)
        assertTrue(rows(other).isEmpty())
        assertFalse(texts(other.window!!.decorView).any { it.contains("支付宝扫一扫") || it.contains("支付宝付款码") })
    }

    @Test fun bothUnsavedFunctionsDispatchOnlyTheirExactPackageBoundUriWithoutSaving() = main { controller, panel ->
        for ((title, expectedUri) in listOf("支付宝扫一扫" to scanUri, "支付宝付款码" to payUri)) {
            val dialog = openMenu(panel)
            click(dialog, title)
            var launch: Intent? = null
            await("$title handoff") {
                if (launch == null) launch = shadowOf(controller.get()).nextStartedActivity
                launch != null
            }
            val target = requireNotNull(launch)
            assertEquals(Intent.ACTION_VIEW, target.action)
            assertEquals(owner, target.`package`)
            assertEquals(expectedUri, target.dataString)
            assertNull("fixed function does not guess a component", target.component)
            assertFalse(target.hasExtra(android.app.SearchManager.QUERY))
            assertFalse(dialog.isShowing)
            assertNull("no fallback or duplicate launch", shadowOf(controller.get()).nextStartedActivity)
            assertTrue("a single click must not save", rules().none { it.packageName == owner })
        }
    }

    @Test fun slowPackageMetadataCannotHideBuiltInFunctionsAndTheyRemainUsableAfterTimeout() = main { controller, panel ->
        val gate = AlipayMenuPackageManagerShadow.Gate().also { AlipayMenuPackageManagerShadow.gate = it }
        try {
            val dialog = openMenu(panel)
            await("package-scoped metadata query blocked") { gate.entered.count == 0L }
            assertEquals(1L, gate.release.count)
            assertEquals(setOf("支付宝扫一扫", "支付宝付款码"), rows(dialog).map { it.title }.toSet())
            assertTrue("FAST app result is not blocked by the menu scan", action(panel, "支付宝，快捷入口") != null)
            await("system scan times out without removing known functions") {
                texts(dialog.window!!.decorView).any { it.contains("系统入口读取超时，已列出的入口仍可尝试打开") }
            }
            assertEquals(1L, gate.release.count)
            assertEquals(setOf("支付宝扫一扫", "支付宝付款码"), rows(dialog).map { it.title }.toSet())
            assertTrue(list(dialog).isEnabled)
            click(dialog, "支付宝扫一扫")
            var launch: Intent? = null
            await("known function opens while metadata remains blocked") {
                if (launch == null) launch = shadowOf(controller.get()).nextStartedActivity
                launch != null
            }
            assertEquals(1L, gate.release.count)
            val target = requireNotNull(launch)
            assertEquals(Intent.ACTION_VIEW, target.action)
            assertEquals(owner, target.`package`)
            assertEquals(scanUri, target.dataString)
            assertNull(target.component)
            assertTrue(rules().none { it.packageName == owner })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { gate.release.countDown() }
    }

    @Test fun longPressAddsASearchableFunctionImmediatelyAndKeepsOneRuleAfterReentry() {
        var savedRule: NativeRouteStore.Rule? = null
        main { controller, panel ->
            val dialog = openMenu(panel)
            val oldAction = action(panel, "支付宝，快捷入口")
            longPress(dialog, "支付宝扫一扫")
            await("function saved and Main reload started") {
                rules().any { it.packageName == owner && it.urlTemplate == scanUri } && !dialog.isShowing
            }
            savedRule = rules().single { it.packageName == owner }
            assertEquals(scanUri, savedRule.urlTemplate)
            assertEquals("deepLink", savedRule.actionType)
            assertTrue(savedRule.enabled)
            assertNull("long press must not execute", shadowOf(controller.get()).nextStartedActivity)
            await("Main rereads saved rules") { action(panel, "支付宝，快捷入口")?.let { it !== oldAction } == true }
            val again = openMenu(panel)
            assertTrue(rows(again).single { it.title == "支付宝扫一扫" }.saved)
            assertEquals(1, rows(again).count { it.title == "支付宝扫一扫" })
            longPress(again, "支付宝扫一扫")
            drainActions()
            assertEquals(savedRule, rules().single { it.packageName == owner })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            again.dismiss()
            for (query in listOf("支付宝扫码", "zfb")) {
                val oldHit = savedHit(panel)
                panel.input.setText(query)
                await("saved scan matches $query in a fresh result") { savedHit(panel)?.let { it !== oldHit } == true }
            }
        }
        main { controller, panel ->
            val oldHit = savedHit(panel)
            panel.input.setText("支付宝扫码")
            await("saved scan searchable after a new Main") { savedHit(panel)?.let { it !== oldHit } == true }
            assertEquals(savedRule, rules().single { it.packageName == owner })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }
}

/** Only Alipay's two fixed function URIs resolve; no other application's URI is synthesized. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class AlipayMenuPackageManagerShadow : ShadowApplicationPackageManager() {
    private val alipay = "com.eg.android.AlipayGphone"
    private fun info(owner: String, title: String, activity: String = "Main") = ResolveInfo().apply {
        nonLocalizedLabel = title
        activityInfo = ActivityInfo().apply {
            packageName = owner; name = "$owner.$activity"; enabled = true; exported = true; nonLocalizedLabel = title
            applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = title }
        }
    }
    private fun handles(intent: Intent): Boolean = intent.action == Intent.ACTION_VIEW && intent.`package` == alipay &&
        intent.dataString in setOf("alipays://platformapi/startapp?saId=10000007", "alipayqr://platformapi/startapp?saId=20000056")

    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            if (intent.`package` == alipay && (flags and PackageManager.GET_META_DATA) != 0) gate?.waitForRelease()
            return listOf(alipay to "支付宝", "org.example.unrelated" to "示例应用")
                .filter { intent.`package` == null || intent.`package` == it.first }
                .map { (owner, label) -> info(owner, label) }.toMutableList()
        }
        if (handles(intent)) return mutableListOf(info(alipay, "支付宝", "FunctionEntry"))
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())

    @Implementation override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? =
        if (handles(intent)) info(alipay, "支付宝", "FunctionEntry") else super.resolveActivity(intent, flags)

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
