package dev.omniflow.omniflow

import android.Manifest
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/** Exercises the real FAST retrieval, ranking and result actions. Alipay is not installed;
 * these are search/navigation checks, not proof that a third-party URI works on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchCommonFunctionFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = "com.eg.android.AlipayGphone"

    @Before fun prepare() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun action(panel: FloatingSearchPanel, titlePrefix: String) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString()?.startsWith(titlePrefix) == true
    }
    private fun await(note: String, diagnostics: (() -> String)? = null, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        val detail = diagnostics?.let { read -> runCatching(read)
            .getOrElse { "diagnostics failed: ${it.javaClass.simpleName}" } }
        fail("Timed out: $note" + (detail?.let { "; $it" } ?: ""))
    }
    /** Failure-only observation of this synthetic fixture; no extra wait, source reads or writes. */
    private fun queryDiagnostics(activity: SearchMainActivity, panel: FloatingSearchPanel): String {
        val presented = ReflectionHelpers.getField<Any?>(activity, "lastPresented")
        val batch = presented?.let { ReflectionHelpers.getField<Any>(it, "batch") }
        val status = batch?.let { ReflectionHelpers.getField<NativeLocalSearch.Result?>(it, "status") }
        val pending = batch?.let { ReflectionHelpers.getField<List<String>>(it, "pendingSources") }
        val coordinator = ReflectionHelpers.getField<Any>(activity, "providers")
        val states = synchronized(coordinator) {
            ReflectionHelpers.getField<Map<String, Any>>(coordinator, "running").mapValues { (_, lane) ->
                ReflectionHelpers.getField<Any>(lane, "state").toString()
            }
        }
        return "fixtureQuery=${panel.input.text}; generation=${ReflectionHelpers.getField<Long>(activity, "requestGeneration")}; " +
            "configurationReady=${ReflectionHelpers.getField<Boolean>(activity, "configurationReady")}; " +
            "presentationComplete=${ReflectionHelpers.getField<Boolean>(activity, "presentationComplete")}; " +
            "directoryActive=${ReflectionHelpers.getField<Any?>(activity, "directorySignal") != null}; " +
            "directoryNeedsRefresh=${NativeLocalSearch.appNamesNeedRefresh(app)}; " +
            "apps=${status?.appDiscoveryStatus}; configured=${status?.configuredShortcutsStatus}; " +
            "picked=${status?.pickedShortcutStatus}; itemCount=${status?.items?.size}; pending=$pending; providers=$states"
    }
    private fun panel(activity: SearchMainActivity): FloatingSearchPanel {
        val panel = views(activity.window.decorView).filterIsInstance<FloatingSearchPanel>().single()
        await("configuration is ready") { action(panel, "来源与快捷入口") != null }
        return panel
    }

    @Test fun savedFunctionIsFoundBySynonymsAcrossTheRealSearchPipeline() {
        val rule = SearchEntryCatalog.toRule(SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" })
            .copy(alias = "my_qr")
        NativeRouteStore.save(app, NativeRouteStore.defaults() + rule)
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = panel(controller.get())
            for (query in listOf("扫一扫", "扫码", "支付宝扫码", "zfb", "alipay", "支付宝 扫码", "\"支付宝扫码\"")) {
                panel.input.setText(query)
                await("saved scan matches $query", diagnostics = { queryDiagnostics(controller.get(), panel) }) {
                    action(panel, rule.name + "，") != null
                }
                assertEquals(query, "my_qr", NativeRouteStore.loadAll(app).single { it.id == rule.id }.alias)
                if (query.contains("支付宝")) assertNull(action(panel, "添加或试用"))
            }
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun unsavedExplicitFunctionOffersOnlyCatalogNavigationAndPreservesTheQuery() {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val panel = panel(activity)
            val query = "支付宝扫码"
            panel.input.setText(query)
            await("unsaved function suggestion") { action(panel, "添加或试用") != null }
            val suggestions = views(panel.results).filter { it.isClickable &&
                it.contentDescription?.toString()?.startsWith("添加或试用") == true }
            assertEquals(1, suggestions.size)
            assertTrue(text(panel.results).any { "试运行" in it })
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(suggestions.single().performClick())
            val target = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(ComponentName(app, SearchCatalogActivity::class.java), target.component)
            assertEquals(SearchCompactPolicy.SHORTCUTS, target.getStringExtra("catalog_group"))
            assertEquals(query, target.getStringExtra("catalog_query"))
            assertNull(target.data)
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(NativeRouteStore.loadAll(app).none { it.packageName == owner })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun staleSuggestionCannotNavigateAfterTheQueryChanges() {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val panel = panel(activity)
            panel.input.setText("支付宝扫码")
            await("first suggestion") { action(panel, "添加或试用") != null }
            val stale = requireNotNull(action(panel, "添加或试用"))
            panel.input.setText("天气")
            stale.performClick() // Direct invocation also exercises the listener's generation guard.
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun disabledAppScopeDoesNotOfferFunctionSuggestions() {
        OmniUiPreferences.write(app, SearchUiPreferences(scopes = SearchScopes(apps = false)))
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = panel(controller.get())
            panel.input.setText("支付宝扫码")
            await("query footer") { action(panel, "使用 ") != null }
            assertNull(action(panel, "添加或试用"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun appShortcutPrivacyPreferenceAlsoSuppressesUnsavedSuggestions() {
        val write = FutureTask {
            SearchAppChoices.update(app, null,
                SearchPersonalPolicy.AppChoice(owner, "支付宝", hidden = true, hideShortcuts = true))
        }
        Thread(write, "test-search-app-choices").apply { isDaemon = true }.start()
        assertEquals(true, write.get(5, TimeUnit.SECONDS)[owner]?.hideShortcuts)
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = panel(controller.get())
            panel.input.setText("支付宝扫码")
            await("query footer") { action(panel, "使用 ") != null }
            assertNull(action(panel, "添加或试用"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
}
