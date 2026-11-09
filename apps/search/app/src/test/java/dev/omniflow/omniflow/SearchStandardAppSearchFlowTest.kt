package dev.omniflow.omniflow

import android.Manifest
import android.app.AlertDialog
import android.app.SearchManager
import android.app.SearchableInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowApplicationPackageManager

/** Real Main UI and Android search dispatch with synthetic public PM declarations.
 * No query is sent to a real application and no third-party search results are asserted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [StandardAppSearchPackageManagerShadow::class, StandardAppSearchManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchStandardAppSearchFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val fixture get() = StandardAppSearchPackageManagerShadow

    @Before fun prepare() {
        fixture.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    @After fun releaseReaders() {
        fixture.gate?.release?.countDown()
        NativeLocalSearch.invalidateCaches()
        fixture.resetState()
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun texts(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun action(panel: FloatingSearchPanel, prefix: String) = views(panel.results).firstOrNull {
        it.isClickable && it.isEnabled && it.contentDescription?.toString()?.startsWith(prefix) == true
    }
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }
    private fun <T> background(action: () -> T): T {
        val task = FutureTask { action() }
        Thread(task, "test-standard-search-setup").apply { isDaemon = true }.start()
        return task.get(5, TimeUnit.SECONDS)
    }
    private fun actionsFinished() {
        // The single action worker queues this after selected-target verification. Main remains
        // paused, so tests can revoke access before the pending UI dispatch is delivered.
        requireNotNull(SearchAsyncWorker.submit {}).get(5, TimeUnit.SECONDS)
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            await("Main configuration ready") { action(panel, "来源与快捷入口") != null }
            block(controller, panel)
        } finally {
            fixture.gate?.release?.countDown()
            controller.pause().stop().destroy()
        }
    }
    private fun chooseDialog(panel: FloatingSearchPanel): AlertDialog {
        await("one standard search action") { action(panel, "在应用中搜索，") != null }
        assertEquals(1, views(panel.results).count {
            it.isClickable && it.contentDescription?.toString()?.startsWith("在应用中搜索，") == true
        })
        assertTrue(requireNotNull(action(panel, "在应用中搜索，")).performClick())
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(dialog.isShowing)
        assertEquals(1, dialog.listView.adapter.count)
        assertEquals("地图内搜", dialog.listView.adapter.getItem(0).toString())
        return dialog
    }
    private fun select(dialog: AlertDialog) {
        val list = dialog.listView
        list.performItemClick(list.adapter.getView(0, null, list), 0, list.adapter.getItemId(0))
    }
    private fun assertNoDispatch(activity: SearchMainActivity) {
        actionsFinished()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun slowDiscoveryDoesNotBlockLocalAppsAndOnlyExplicitChoiceSendsTheCurrentQuery() {
        val gate = StandardAppSearchPackageManagerShadow.Gate().also { fixture.gate = it }
        main { controller, panel ->
            val activity = controller.get()
            val original = NativeRouteStore.loadAll(app)
            assertEquals(0, fixture.discoveryCalls.get())
            panel.input.setText("咖啡")
            await("FAST local app before standard discovery returns") {
                action(panel, "咖啡地图，") != null && gate.entered.count == 0L
            }
            assertNull(action(panel, "在应用中搜索，"))
            assertNull(shadowOf(activity).nextStartedActivity)
            gate.release.countDown()
            await("public endpoints arrive asynchronously") { action(panel, "在应用中搜索，") != null }
            val query = "手冲 咖啡 + & 50%#? 🎵"
            panel.input.setText(query)
            val dialog = chooseDialog(panel)
            assertNull(shadowOf(activity).nextStartedActivity)
            select(dialog)
            actionsFinished()
            shadowOf(Looper.getMainLooper()).idle()
            val launch = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_SEARCH, launch.action)
            assertEquals(ComponentName(fixture.owner, fixture.searchClass), launch.component)
            assertEquals(query, launch.getStringExtra(SearchManager.QUERY))
            assertEquals(query, launch.getStringExtra(SearchManager.USER_QUERY))
            assertNull(launch.data)
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(original, NativeRouteStore.loadAll(app))
            assertFalse("discovery must never receive the user's query", fixture.queryWasSentDuringDiscovery)
        }
    }

    @Test fun timedOutDiscoveryKeepsFastResultsAndDoesNotClaimNoSearchableApps() {
        fixture.gate = StandardAppSearchPackageManagerShadow.Gate()
        main { controller, panel ->
            panel.input.setText("咖啡")
            await("standard discovery timeout") {
                texts(panel.results).any { it.contains("应用搜索入口") && it.contains("超时") }
            }
            assertNotNull(action(panel, "咖啡地图，"))
            assertNull(action(panel, "在应用中搜索，"))
            assertFalse(texts(panel.results).any { it.contains("没有可搜索应用") })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun changingTheQueryDismissesThePickerAndItsOldSelectionCannotExecute() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            val old = chooseDialog(panel)
            panel.input.setText("书店")
            assertFalse(old.isShowing)
            select(old) // Deliberately invoke the stale listener after dismissal.
            assertNoDispatch(controller.get())
            val current = chooseDialog(panel)
            select(current)
            actionsFinished()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("书店", requireNotNull(shadowOf(controller.get()).nextStartedActivity)
                .getStringExtra(SearchManager.QUERY))
        }
    }

    @Test fun pausedSessionCannotExecuteASelectionWhoseBackgroundValidationAlreadyCompleted() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            controller.pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            controller.resume()
            await("new session is ready") { action(panel, "在应用中搜索，") != null }
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun hiddenPreferenceChangedAfterVerificationRevokesTheQueuedSelection() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            background { SearchAppChoices.update(app, null,
                SearchPersonalPolicy.AppChoice(fixture.owner, "地图", hidden = true, hideShortcuts = true)) }
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(texts(panel).any { it.contains("应用偏好已改变") })
            controller.pause().resume()
            await("hidden preferences reloaded") {
                action(panel, "使用 ") != null && texts(panel.results).none { it.contains("正在补充") }
            }
            assertNull(action(panel, "在应用中搜索，"))
        }
    }

    @Test fun revokedTargetPermissionIsRecheckedAtDispatchAfterBackgroundVerification() {
        fixture.permission = Manifest.permission.READ_CONTACTS
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(texts(panel).any { it.contains("无法打开此应用搜索") })
        }
    }

    @Test fun disabledAppScopeAndExplicitSourceCommandsNeverStartStandardDiscovery() {
        OmniUiPreferences.write(app, SearchUiPreferences(scopes = SearchScopes(apps = false)))
        main { controller, panel ->
            panel.input.setText("咖啡")
            await("disabled app scope query") { action(panel, "使用 ") != null }
            assertNull(action(panel, "在应用中搜索，"))
            assertEquals(0, fixture.discoveryCalls.get())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
        OmniUiPreferences.write(app, SearchUiPreferences())
        main { controller, panel ->
            panel.input.setText("g 咖啡")
            await("explicit configured source query") { action(panel, "使用 Google 搜索，") != null }
            assertNull(action(panel, "在应用中搜索，"))
            assertEquals(0, fixture.discoveryCalls.get())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }
}

@Implements(SearchManager::class)
class StandardAppSearchManagerShadow {
    @Implementation fun getSearchablesInGlobalSearch(): List<SearchableInfo> = emptyList()
    @Implementation fun getSearchableInfo(component: ComponentName): SearchableInfo? = null
}

/** Only the public ACTION_SEARCH metadata lane can be delayed; launcher reads stay independent. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class StandardAppSearchPackageManagerShadow : ShadowApplicationPackageManager() {
    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun awaitRelease() {
            entered.countDown()
            while (release.count != 0L) {
                try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { /* Simulated uncooperative PM. */ }
            }
        }
    }
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_SEARCH) {
            queryWasSentDuringDiscovery = queryWasSentDuringDiscovery || intent.extras?.isEmpty == false || intent.data != null
            if (intent.`package` == null) {
                discoveryCalls.incrementAndGet()
                gate?.awaitRelease()
            }
            return if (intent.`package` == null || intent.`package` == owner)
                mutableListOf(row(searchClass, "地图内搜")) else mutableListOf()
        }
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true)
            return mutableListOf(row("$owner.Main", "咖啡地图"))
        return super.queryIntentActivities(intent, flags)
    }

    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())

    @Implementation override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo =
        if (component.packageName == owner) row(component.className,
            if (component.className == searchClass) "地图内搜" else "咖啡地图").activityInfo
        else super.getActivityInfo(component, flags)

    companion object {
        const val owner = "org.example.standardsearch"
        const val searchClass = "$owner.Search"
        @Volatile var permission: String? = null
        @Volatile var gate: Gate? = null
        @Volatile var queryWasSentDuringDiscovery = false
        val discoveryCalls = AtomicInteger()
        private fun row(className: String, label: String) = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = owner; name = className; exported = true; enabled = true
                nonLocalizedLabel = label
                permission = if (className == searchClass) Companion.permission else null
                applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = label }
            }
        }
        @JvmStatic @Resetter fun resetState() {
            gate?.release?.countDown(); gate = null; permission = null
            queryWasSentDuringDiscovery = false; discoveryCalls.set(0)
        }
    }
}
