package dev.omniflow.omniflow

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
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
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAdvancedActionsFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun <T> worker(block: () -> T): T {
        val task = FutureTask<T> { block() }; Thread(task, "advanced-ui-fixture").start(); return task.get(5, TimeUnit.SECONDS)
    }
    @Before fun reset() { worker { NativeRouteStore.save(app, NativeRouteStore.defaults()) } }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun button(activity: SearchAdvancedActionsActivity, text: String) = views(activity.window.decorView).filterIsInstance<Button>().single { it.text.toString() == text }
    private fun field(activity: SearchAdvancedActionsActivity, name: String) = ReflectionHelpers.getField<EditText>(activity, name)
    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); if (condition()) return; Thread.sleep(5) }
        fail("Advanced editor did not complete its worker callback")
    }
    private fun fill(activity: SearchAdvancedActionsActivity) {
        field(activity, "name").setText("Example entry")
        field(activity, "action").setText("com.example.OPEN")
        field(activity, "component").setText("com.example.app/.Entry")
    }
    @Test fun previewAndSaveNeverLaunchTarget() {
        val controller = Robolectric.buildActivity(SearchAdvancedActionsActivity::class.java).setup()
        try {
            val activity = controller.get(); fill(activity)
            button(activity, "校验并预览").performClick()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(4, worker { NativeRouteStore.loadAll(app).size })
            button(activity, "保存入口").performClick()
            await { ReflectionHelpers.getField<NativeRouteStore.Rule?>(activity, "expected") != null }
            assertEquals(5, worker { NativeRouteStore.loadAll(app).size })
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun rotationKeepsDraftAndStableIdentityWithoutPersistingIt() {
        val controller = Robolectric.buildActivity(SearchAdvancedActionsActivity::class.java).setup()
        try {
            var activity = controller.get(); fill(activity)
            field(activity, "data").setText("sample://open?q={query}")
            val id = ReflectionHelpers.getField<String>(activity, "newId")
            controller.recreate(); activity = controller.get()
            assertEquals("Example entry", field(activity, "name").text.toString())
            assertEquals("sample://open?q={query}", field(activity, "data").text.toString())
            assertEquals(id, ReflectionHelpers.getField<String>(activity, "newId"))
            assertEquals(4, worker { NativeRouteStore.loadAll(app).size })
            button(activity, "保存入口").performClick()
            await { ReflectionHelpers.getField<NativeRouteStore.Rule?>(activity, "expected") != null }
            assertEquals(id, worker { NativeRouteStore.loadAll(app).last().id })
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun editingNamePreservesLargeTypedExtrasBeyondOldTextLimit() {
        val extras = (0 until 8).map { SearchIntentExtra("field$it", "string", "x".repeat(3000)) }
        val rule = NativeRouteStore.Rule("large", "Large", "", "", "specifiedApp", "intent", "com.example.app", "com.example.app.Entry",
            showInDock = false, advancedIntent = SearchAdvancedIntentSpec("com.example.OPEN", component = "com.example.app/.Entry", extras = extras))
        worker { NativeRouteStore.save(app, NativeRouteStore.defaults() + rule) }
        val controller = Robolectric.buildActivity(SearchAdvancedActionsActivity::class.java,
            Intent(app, SearchAdvancedActionsActivity::class.java).putExtra("rule_id", rule.id)).setup()
        try {
            val activity = controller.get()
            await { ReflectionHelpers.getField<Boolean>(activity, "ready") }
            assertTrue(field(activity, "extras").text.length > 16384)
            field(activity, "name").setText("Renamed")
            button(activity, "保存入口").performClick()
            await { ReflectionHelpers.getField<NativeRouteStore.Rule?>(activity, "expected")?.name == "Renamed" }
            assertEquals(rule.copy(name = "Renamed"), worker { NativeRouteStore.loadAll(app).last() })
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun rotationWhileSaveQueuedKeepsFieldsAndReconcilesExactlyThatSave() {
        val controller = Robolectric.buildActivity(SearchAdvancedActionsActivity::class.java).setup()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val barrier = requireNotNull(SearchAsyncWorker.submit { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) })
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            var activity = controller.get(); fill(activity)
            val id = ReflectionHelpers.getField<String>(activity, "newId")
            button(activity, "保存入口").performClick()
            assertFalse(ReflectionHelpers.getField<Boolean>(activity, "ready"))
            controller.recreate(); activity = controller.get()
            assertEquals("Example entry", field(activity, "name").text.toString())
            assertEquals("com.example.app/.Entry", field(activity, "component").text.toString())
            assertEquals(id, ReflectionHelpers.getField<String>(activity, "newId"))
            assertFalse(ReflectionHelpers.getField<Boolean>(activity, "ready"))
            release.countDown(); barrier.get(5, TimeUnit.SECONDS)
            await { ReflectionHelpers.getField<Boolean>(activity, "ready") }
            assertEquals(id, ReflectionHelpers.getField<NativeRouteStore.Rule>(activity, "expected").id)
            assertEquals(1, worker { NativeRouteStore.loadAll(app).count { it.id == id } })
            button(activity, "保存入口").performClick()
            await { ReflectionHelpers.getField<Boolean>(activity, "ready") }
            assertEquals(1, worker { NativeRouteStore.loadAll(app).count { it.id == id } })
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { release.countDown(); controller.pause().stop().destroy() }
    }
}
