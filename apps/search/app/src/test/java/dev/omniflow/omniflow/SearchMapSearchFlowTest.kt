package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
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
import org.robolectric.shadows.ShadowAlertDialog

/** Exercises the actual catalog/save/Main handoff. Android launches are simulated;
 * this does not claim a real installed map app displayed the requested results.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchMapSearchFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val amap get() = SearchAppAdapterRegistry.load(app).adapters.single { it.id == "amap-poi-search" }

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

    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }

    private fun catalog() = Robolectric.buildActivity(SearchCatalogActivity::class.java,
        Intent(app, SearchCatalogActivity::class.java).putExtra("catalog_query", "高德")
            .putExtra("catalog_group", SearchCompactPolicy.SEARCH)).setup()

    private fun rowButton(activity: SearchCatalogActivity): Button? {
        val label = views(activity.window.decorView).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == amap.name } ?: return null
        return views(label.parent as View).filterIsInstance<Button>().firstOrNull()
    }

    private fun clickRow(activity: SearchCatalogActivity, action: String) {
        await("map row / $action") { rowButton(activity)?.let { it.isEnabled && it.text.toString() == action } == true }
        assertTrue(requireNotNull(rowButton(activity)).performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialog(positive: String): AlertDialog {
        var result: AlertDialog? = null
        await("dialog $positive") {
            result = ShadowAlertDialog.getLatestAlertDialog()
            result?.let { it.isShowing && it.getButton(AlertDialog.BUTTON_POSITIVE)?.text?.toString() == positive } == true
        }
        return requireNotNull(result)
    }

    private fun clickDialog(dialog: AlertDialog, which: Int = AlertDialog.BUTTON_POSITIVE) {
        assertTrue(dialog.getButton(which).performClick())
        // AlertController posts ordinary button callbacks onto the main Handler.
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun launched(activity: Activity): Intent {
        var result: Intent? = null
        await("package-bound map handoff") { result = shadowOf(activity).nextStartedActivity; result != null }
        assertNull("one explicit action must create only one handoff", shadowOf(activity).nextStartedActivity)
        return requireNotNull(result)
    }

    private fun assertMapSearch(intent: Intent, query: String) {
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("com.autonavi.minimap", intent.`package`)
        assertNull(intent.component)
        val uri = URI(requireNotNull(intent.dataString))
        assertEquals("androidamap", uri.scheme)
        assertEquals("poi", uri.host)
        val raw = uri.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(setOf("sourceApplication", "keywords", "dev"), raw.keys)
        assertEquals("OmniFlow", raw["sourceApplication"])
        assertEquals("0", raw["dev"])
        // Compare an independent encoder, then decode once. Double-encoding, leaked '&'
        // parameters, changed '+' and reuse of the trial term all fail these assertions.
        assertEquals(URLEncoder.encode(query, "UTF-8").replace("+", "%20"), raw["keywords"])
        assertEquals(query, URLDecoder.decode(requireNotNull(raw["keywords"]), "UTF-8"))
        assertNull(uri.fragment)
    }

    private fun trial(activity: SearchCatalogActivity, term: String, action: String = "试运行") {
        clickRow(activity, action)
        val prompt = dialog("打开目标 App")
        views(prompt.window!!.decorView).filterIsInstance<EditText>().single().setText(term)
        clickDialog(prompt)
        assertMapSearch(launched(activity), term)
    }

    private fun savedMaps() = NativeRouteStore.loadAll(app).filter {
        it.actionType == "app_search" && it.packageName == amap.packageName && it.urlTemplate == amap.urlTemplate
    }

    @Test fun trialKeywordIsNotReusedByMainDockOrTheSavedCustomAlias() {
        val trialTerm = "咖啡 A+1 & 20%#?"
        val catalog = catalog()
        val saved: NativeRouteStore.Rule
        try {
            trial(catalog.get(), trialTerm)
            assertTrue(savedMaps().isEmpty())
            catalog.userLeaving().pause().resume()
            clickDialog(dialog("正常，添加"))
            await("map source is saved") { savedMaps().size == 1 }
            saved = savedMaps().single()
            assertTrue(saved.enabled && saved.dockVisible && saved.acceptsQuery)
            assertEquals(amap.urlTemplate, saved.urlTemplate)
            assertTrue(saved.urlTemplate.contains("{query}"))
        } finally { catalog.pause().stop().destroy() }

        // Represents a user's existing custom alias, without creating a second source.
        val customized = saved.copy(alias = "places")
        NativeRouteStore.update(app) { current -> current.map { if (it.id == saved.id) customized else it } }
        val main = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(main.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            fun dock() = views(panel.sources).firstOrNull { it.isClickable && it.isEnabled &&
                it.contentDescription?.toString() == "立即使用 ${customized.name} 搜索" }
            await("saved source is in Main Dock") { dock() != null }
            val nextTerm = "书店 B+C & 50%#? 星🌟"
            assertNotEquals(trialTerm, nextTerm)
            panel.input.setText(nextTerm)
            assertTrue(requireNotNull(dock()).performClick())
            assertMapSearch(launched(main.get()), nextTerm)

            val aliasTerm = "公园 D+E & 80%#?"
            panel.input.setText("places $aliasTerm")
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertMapSearch(launched(main.get()), aliasTerm)
            assertEquals(listOf(customized), savedMaps())
            assertEquals(saved.id, savedMaps().single().id)
            assertNull(shadowOf(main.get()).lastRequestedPermission)
        } finally { main.pause().stop().destroy() }
    }

    @Test fun failedRetestCanDisableThenRestoreTheSameCustomizedSourceThroughCatalogActions() {
        val spec = amap
        val entry = SearchEntryCatalog.Entry("adapter:${spec.id}", spec.name, "", "",
            SearchEntryCatalog.Kind.APP_SEARCH, spec.urlTemplate, packageName = spec.packageName, adapterId = spec.id)
        val original = SearchEntryCatalog.toRule(entry).copy(id = "saved-map", alias = "places",
            iconKey = "star", showInDock = false)
        NativeRouteStore.save(app, NativeRouteStore.defaults() + original)
        val catalog = catalog()
        try {
            trial(catalog.get(), "咖啡", "复测")
            catalog.userLeaving().pause().resume()
            clickDialog(dialog("已确认"), AlertDialog.BUTTON_NEGATIVE)
            clickDialog(dialog("停用来源"))
            await("saved map source disabled") { savedMaps().single().enabled == false }
            assertEquals(listOf(original.copy(enabled = false)), savedMaps())

            trial(catalog.get(), "书店", "试运行 / 启用")
            catalog.userLeaving().pause().resume()
            clickDialog(dialog("正常，重新启用"))
            await("same map source restored") { savedMaps().single().enabled }
            assertEquals(listOf(original), savedMaps())
            assertNull(shadowOf(catalog.get()).nextStartedActivity)
        } finally { catalog.pause().stop().destroy() }
    }
}
