package dev.omniflow.omniflow

import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Button
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BackupAtomicFileRenameShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchQuickActionsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun entry(name: String, kind: String = "qr", target: String = "", owner: String = "") =
        SearchQuickActionStore.Entry(UUID.randomUUID().toString(), name, kind, target, owner)
    private fun <T> worker(block: () -> T): T = FutureTask(block).let { Thread(it).start(); it.get(20, TimeUnit.SECONDS) }
    @Test fun preservesOrderEnableStateAndAllReferenceKinds() {
        val rows = listOf(entry("微信", "app", "com.example.chat"), entry("自定义", "rule", "test_rule"),
            entry("系统", "system", "scan?id=1", "com.example.chat"), entry("静态", "static", "a".repeat(64), "com.example.chat"),
            entry("创建器", "picked", "picked_id", "com.example.chat"), entry("分词", "words").copy(enabled = false))
        assertEquals(rows, SearchQuickActionStore.decode(SearchQuickActionStore.encode(rows)))
        assertTrue(SearchIconTarget.validOverrideKey(rows[0].iconKey))
    }
    @Test fun rejectsForeignFieldsWrongTypesDuplicateIdsAndTooManyActions() {
        val row = entry("扫码")
        assertTrue(runCatching { SearchQuickActionStore.encode(listOf(row, row)) }.isFailure)
        assertTrue(runCatching { SearchQuickActionStore.encode((1..25).map { entry("$it") }) }.isFailure)
        val raw = JSONObject(SearchQuickActionStore.encode(listOf(row)))
        raw.getJSONArray("actions").getJSONObject(0).put("enabled", "true")
        assertTrue(runCatching { SearchQuickActionStore.decode(raw.toString()) }.isFailure)
        assertTrue(runCatching { SearchQuickActionStore.encode(listOf(row.copy(kind = "shell", target = "touch file"))) }.isFailure)
        assertTrue(runCatching { SearchQuickActionStore.encode(listOf(row.copy(target = "injected"))) }.isFailure)
    }
    @Test fun restorationPreservesIncomingOrderAndUnrelatedLocalItems() {
        val a = entry("A"); val b = entry("B"); val c = entry("C")
        val changed = b.copy(name = "renamed")
        assertEquals(listOf(changed, a, c), SearchQuickActionStore.merge(listOf(a, b, c), listOf(changed, a), SearchImportPolicy.Mode.REPLACE_CONFLICTS))
        assertEquals(listOf(a, b, c), SearchQuickActionStore.merge(listOf(a, b, c), listOf(changed, a), SearchImportPolicy.Mode.KEEP_CURRENT))
    }
    @Test fun staleConfigurationCannotOverwriteNewChoicesOrExecuteRemovedAction() = worker {
        val before = SearchQuickActionStore.read(app)
        val added = entry("扫码")
        SearchQuickActionStore.replace(app, before, listOf(added))
        assertTrue(runCatching { SearchQuickActionStore.replace(app, before, emptyList()) }.isFailure)
        SearchQuickActionStore.replace(app, listOf(added), emptyList())
        assertTrue(runCatching { SearchQuickActionTargets.prepare(app, added) }.isFailure)
        assertTrue(SearchQuickActionStore.read(app).isEmpty())
    }
    @Test fun missingTargetCanBeBackedUpWithoutExecutingOrInventingAnApp() = worker {
        val row = entry("待恢复入口", "rule", "not_installed_rule")
        val before = SearchQuickActionStore.read(app)
        SearchQuickActionStore.replace(app, before, listOf(row))
        val raw = SearchBackupStore.export(app, setOf("quickActions"))
        assertEquals(3, JSONObject(raw).getInt("version"))
        val bundle = SearchBackupStore.decode(raw)
        SearchQuickActionStore.replace(app, listOf(row), emptyList())
        val preview = SearchBackupStore.preview(app, bundle, "quickActions", SearchImportPolicy.Mode.REPLACE_CONFLICTS)
        assertTrue(SearchQuickActionStore.read(app).isEmpty())
        SearchBackupStore.apply(app, preview)
        assertEquals(listOf(row), SearchQuickActionStore.read(app))
        assertTrue(runCatching { SearchQuickActionTargets.prepare(app, row) }.isFailure)
    }
    @Test fun actionStripDoesNotRebuildWhenQueryChanges() {
        val panel = FloatingSearchPanel(app, {}, {}, {}, {})
        var opened = 0
        val row = entry("测试动作")
        panel.setQuickActions(listOf(row), emptyMap(), { opened++ }, {})
        fun find(view: View): TextView? {
            if (view is TextView && view.text.toString() == row.name) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        val label = find(panel)!!
        panel.input.setText("微")
        panel.input.setText("微信")
        panel.input.setText("")
        assertSame(label, find(panel))
        assertEquals(0, opened)
        (label.parent as View).performClick()
        assertEquals(1, opened)
    }
    @Test fun pausedManagerClosesEditingDialogAndLeavesStoredConfigurationIntact() {
        val before = worker { SearchQuickActionStore.read(app) }
        val controller = Robolectric.buildActivity(SearchQuickActionsActivity::class.java).setup()
        val activity = controller.get()
        fun buttons(view: View): List<Button> = when (view) {
            is Button -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
            else -> emptyList()
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (buttons(activity.window.decorView).none { it.text.toString().startsWith("编辑 ") } && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10)
        }
        buttons(activity.window.decorView).first { it.text.toString().startsWith("编辑 ") }.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        controller.pause()
        assertFalse(dialog.isShowing)
        assertEquals(before, worker { SearchQuickActionStore.read(app) })
        controller.stop().destroy()
    }
}
