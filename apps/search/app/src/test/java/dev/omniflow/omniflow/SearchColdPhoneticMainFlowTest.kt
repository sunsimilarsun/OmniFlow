package dev.omniflow.omniflow

import android.Manifest
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.ThreadPoolExecutor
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
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/** Real first-batch/optional-enrichment UI flow. ICU and installed app metadata are fixtures;
 * this proves ordering/cancellation, not a phone latency or actual third-party launch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    instrumentedPackages = ["dev.omniflow.omniflow.NativeLocalSearch"],
    shadows = [SearchColdPinyinShadow::class, SearchColdLauncherShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchColdPhoneticMainFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var currentPanel: FloatingSearchPanel? = null

    @Before fun prepare() {
        SearchColdPinyinShadow.resetState()
        SearchColdLauncherShadow.resetState()
        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.requireControlledSandbox()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }
    @After fun cleanup() {
        SearchColdPinyinShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }
    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text(view: View) = views(view).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
    private fun action(panel: FloatingSearchPanel, name: String) = views(panel.results).firstOrNull {
        it.isClickable && it.isEnabled && it.contentDescription?.toString()?.startsWith("$name，") == true
    }
    private fun await(note: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note; input=${currentPanel?.input?.text}; rows=${currentPanel?.let { text(it.results) }}; " +
            SearchColdPinyinShadow.diagnostics())
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            currentPanel = panel
            await("configuration") { action(panel, "来源与快捷入口") != null }
            block(controller, panel)
        } finally {
            SearchColdPinyinShadow.gate?.release?.countDown()
            controller.pause().stop().destroy()
            currentPanel = null
        }
    }
    private fun blockIcu() = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }

    @Test fun firstNamedApplicationIsVisibleWhileIcuIsBlockedAndPinyinArrivesLater() {
        val gate = blockIcu()
        main { controller, panel ->
            panel.input.setText("wei")
            await("name-only first batch while ICU is blocked") {
                action(panel, "Wei Notes") != null && gate.entered.count == 0L
            }
            val first = requireNotNull(action(panel, "Wei Notes"))
            assertNull(action(panel, "微讯"))
            assertTrue(text(panel.results).contains("拼音匹配"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            gate.release.countDown()
            await("phonetic recall") { action(panel, "微讯") != null }
            assertSame("The unchanged first result remains usable as enrichment arrives", first, action(panel, "Wei Notes"))
            assertEquals("wei", panel.input.text.toString())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun newQueryDoesNotAcceptTheBlockedPreviousQuerysPhoneticMatches() {
        val gate = blockIcu()
        main { controller, panel ->
            panel.input.setText("wei")
            await("old first batch") { action(panel, "Wei Notes") != null && gate.entered.count == 0L }
            panel.input.setText("Notes")
            await("new first batch independent of previous ICU") {
                action(panel, "Wei Notes") != null && text(panel.results).contains("Notes")
            }
            gate.release.countDown()
            await("new enrichment has settled") {
                action(panel, "使用 Google 搜索") != null && !text(panel.results).contains("正在补充")
            }
            assertEquals("Notes", panel.input.text.toString())
            assertNotNull(action(panel, "Wei Notes"))
            assertNull("A late wei result must not enter the Notes query", action(panel, "微讯"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun timedOutPhoneticsKeepNameResultsAndCannotPublishAfterTheDeadline() {
        val gate = blockIcu()
        main { controller, panel ->
            panel.input.setText("wei")
            await("first name result") { action(panel, "Wei Notes") != null && gate.entered.count == 0L }
            val first = requireNotNull(action(panel, "Wei Notes"))
            await("explicit enrichment timeout") { text(panel.results).contains("拼音匹配补充超时") }
            assertSame(first, action(panel, "Wei Notes"))
            assertNull(action(panel, "微讯"))
            assertNotNull(action(panel, "使用 Google 搜索"))
            gate.release.countDown()
            // A barrier behind the real lane drains the ignored ICU result without a timing sleep.
            val coordinator: Any = ReflectionHelpers.getField(controller.get(), "providers")
            val workers: Map<String, ThreadPoolExecutor> = ReflectionHelpers.getField(coordinator, "workers")
            workers.getValue("phonetic").submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Timed-out work cannot turn into a later successful batch", action(panel, "微讯"))
            assertSame(first, action(panel, "Wei Notes"))
            assertTrue(text(panel.results).contains("拼音匹配补充超时"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }
}
