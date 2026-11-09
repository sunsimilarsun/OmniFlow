package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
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

/** Real PhoneWindow and Activity lifecycle: no window/controller mocks hide startup failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchShortcutPageStartupTest {
    class EarlyContrastActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Run at the same lifecycle point as the affected production pages,
            // before ActivityController.create() completes its window setup.
            OmniNativeUi.applySystemBarContrast(window, false)
            setContentView(TextView(this).apply { text = "content" })
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        NativeShortcutSearch.invalidate()
        shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
            .setHasShortcutHostPermission(false)
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun text(activity: Activity): String = views(activity.window.decorView)
        .filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }

    private fun awaitDiagnostic(activity: Activity) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if ("系统状态：" in text(activity)) return
            Thread.sleep(8)
        }
        fail("Directory did not render its real load result: ${text(activity)}")
    }

    @Test fun permissionPageButtonOpensDiagnosticsWithoutShortcutHostPermission() {
        val access = Robolectric.buildActivity(SearchAccessActivity::class.java).create()
        try {
            val activity = access.get()
            val button = views(activity.window.decorView).filterIsInstance<Button>()
                .single { it.text.toString() == "查看全部快捷方式与诊断" }
            assertTrue(button.performClick())
            val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(ComponentName(app, SearchShortcutsActivity::class.java), intent.component)
            val directory = Robolectric.buildActivity(SearchShortcutsActivity::class.java, intent).setup()
            try {
                awaitDiagnostic(directory.get())
                assertTrue(text(directory.get()).contains("全部快捷方式 · 当前资料"))
                assertTrue(text(directory.get()).contains("host_permission_required"))
                assertFalse(directory.get().isFinishing)
                assertNull("opening diagnostics must not request authorization", shadowOf(directory.get()).nextStartedActivity)
                assertNull(shadowOf(directory.get()).lastRequestedPermission)
            } finally { directory.pause().stop().destroy() }
        } finally { access.destroy() }
    }

    @Test fun diagnosticsRestoreQueryAndRemainUsableAfterRecreationAndReturn() {
        val intent = Intent(app, SearchShortcutsActivity::class.java).putExtra("query", "initial")
        val directory = Robolectric.buildActivity(SearchShortcutsActivity::class.java, intent).setup()
        try {
            awaitDiagnostic(directory.get())
            views(directory.get().window.decorView).filterIsInstance<EditText>().single().setText("保存的关键词")
            directory.recreate()
            awaitDiagnostic(directory.get())
            assertEquals("保存的关键词", views(directory.get().window.decorView)
                .filterIsInstance<EditText>().single().text.toString())
            directory.pause().stop().restart().start().resume().visible()
            awaitDiagnostic(directory.get())
            assertTrue(views(directory.get().window.decorView).filterIsInstance<Button>()
                .single { it.text.toString() == "刷新" }.performClick())
            awaitDiagnostic(directory.get())
            assertFalse(directory.get().isFinishing)
            assertNull(shadowOf(directory.get()).nextStartedActivity)
        } finally { directory.pause().stop().destroy() }
    }

    @Test fun systemBarContrastCanRunBeforeContentAndStillUpdatesBothIconModes() {
        val controller = Robolectric.buildActivity(EarlyContrastActivity::class.java).create()
        try {
            val activity = controller.get()
            controller.start().resume().visible()
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            assertEquals(light, requireNotNull(activity.window.insetsController).systemBarsAppearance and light)
            OmniNativeUi.applySystemBarContrast(activity.window, true)
            assertEquals(0, requireNotNull(activity.window.insetsController).systemBarsAppearance and light)
            OmniNativeUi.applySystemBarContrast(activity.window, false)
            assertEquals(light, requireNotNull(activity.window.insetsController).systemBarsAppearance and light)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun otherPagesUsingContrastBeforeContentAlsoCreateTheirRealViews() {
        for (page in listOf(SearchBackupActivity::class.java, SearchPersonalActivity::class.java)) {
            val controller = Robolectric.buildActivity(page).create()
            try {
                val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
                assertTrue("${page.simpleName} must install its content", content.childCount > 0)
                assertFalse(controller.get().isFinishing)
                assertNull(shadowOf(controller.get()).nextStartedActivity)
            } finally { controller.destroy() }
        }
    }
}
