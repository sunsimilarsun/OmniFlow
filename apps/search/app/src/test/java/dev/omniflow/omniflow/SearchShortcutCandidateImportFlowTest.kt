package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchShortcutCandidateImportFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun raw(id: String = "photo-capture", uri: String = "samplephoto://capture") =
        """{"schemaVersion":1,"shortcuts":[{"id":"$id","name":"拍照功能","packageName":"org.example.photo","uri":"$uri"}]}"""

    @Before fun prepare() {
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
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        fail("Timed out: $note; toast=${ShadowToast.getTextOfLatestToast()}; " +
            "dialogShowing=${dialog?.isShowing}; positive=${dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.text}")
    }
    private fun <T> background(block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-shortcut-import").apply { isDaemon = true }.start()
        return task.get(5, TimeUnit.SECONDS)
    }
    private fun button(activity: SearchSettingsActivity, title: String) =
        views(activity.window.decorView).filterIsInstance<Button>().singleOrNull { it.text.toString() == title }

    private fun preview(activity: SearchSettingsActivity): AlertDialog {
        val label = "导入应用快捷入口 JSON（候选）"
        await("import action") { button(activity, label)?.isEnabled == true }
        assertTrue(requireNotNull(button(activity, label)).performClick())
        // Dialog's queued onShow installs the custom check handler before a user can tap it.
        shadowOf(Looper.getMainLooper()).idle()
        val input = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        views(input.window!!.decorView).filterIsInstance<EditText>().single().setText(raw())
        assertTrue(input.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        var confirmation: AlertDialog? = null
        await("candidate preview") {
            confirmation = ShadowAlertDialog.getLatestAlertDialog()
            confirmation?.let { it !== input && it.isShowing &&
                it.getButton(AlertDialog.BUTTON_POSITIVE)?.text?.toString() == "确认导入" } == true
        }
        return requireNotNull(confirmation)
    }

    @Test fun settingsImportAndExportCandidatesDoNotSaveOrLaunchThem() {
        val controller = Robolectric.buildActivity(SearchSettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val before = NativeRouteStore.loadAll(app)
            val confirmation = preview(activity)
            assertTrue(background { SearchImportedShortcutRegistry.load(app).entries.isEmpty() })
            assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            await("candidate committed") { background { SearchImportedShortcutRegistry.load(app).entries.size == 1 } }
            assertEquals(before, NativeRouteStore.loadAll(app))
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(requireNotNull(button(activity, "复制应用快捷入口候选 JSON")).performClick())
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            await("candidate exported") { clipboard.primaryClip?.description?.label?.toString() == "OmniFlow Search shortcut candidates" }
            assertEquals(SearchImportedShortcutRegistry.parse(raw()),
                SearchImportedShortcutRegistry.parse(clipboard.primaryClip!!.getItemAt(0).text.toString()))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun importConfirmationCannotOverwriteAChangedCandidateLibrary() {
        val controller = Robolectric.buildActivity(SearchSettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val before = NativeRouteStore.loadAll(app)
            val confirmation = preview(activity)
            val replacement = raw("photo-album", "samplephoto://album")
            background { SearchImportedShortcutRegistry.replaceCustom(app, replacement) }
            assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            await("stale import rejected") { ShadowToast.getTextOfLatestToast()?.contains("导入未确认") == true }
            assertEquals(SearchImportedShortcutRegistry.parse(replacement),
                background { SearchImportedShortcutRegistry.load(app).entries })
            assertEquals(before, NativeRouteStore.loadAll(app))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
}
