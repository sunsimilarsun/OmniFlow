package dev.omniflow.omniflow

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWindowManagerImpl

/** SR-002: the real activity must cover both its glass controls and the gaps between them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35], qualifiers = "zh-rCN-w390dp-h844dp-mdpi",
    shadows = [SearchBackdropWindowShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchBackdropTest {
    private lateinit var controller: ActivityController<SearchMainActivity>
    private val activity get() = controller.get()
    private val root get() = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
    private val panel get() = root.getChildAt(0) as FloatingSearchPanel
    private val app get() = RuntimeEnvironment.getApplication()
    private val background get() = (root.background as? ColorDrawable)?.color ?: Color.TRANSPARENT

    @Before fun prepare() {
        SearchBackdropWindowShadow.resetBackdrop()
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        OmniUiPreferences.write(app, SearchUiPreferences(theme = OmniThemeMode.LIGHT))
        controller = Robolectric.buildActivity(SearchMainActivity::class.java).create()
    }

    @After fun finish() {
        controller.close()
        SearchBackdropWindowShadow.resetBackdrop()
    }

    private fun show() {
        controller.start().resume().visible()
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 390, 844)
    }

    private fun frames() {
        repeat(10) {
            activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        }
    }

    private fun verifyFallback(dark: Boolean) {
        val palette = OmniPalette(dark)
        assertEquals("No readable content from another task may show through", 255, Color.alpha(background))
        assertEquals(palette.surface, background)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, root.layoutParams.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, root.layoutParams.height)
        assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        if (Build.VERSION.SDK_INT < 35) {
            assertEquals(background, activity.window.statusBarColor)
            assertEquals(if (Build.VERSION.SDK_INT < 26) Color.BLACK else background,
                activity.window.navigationBarColor)
        }
    }

    @Test fun noBlurCoversFirstFrameBlankResultsAndTypedQuery() {
        verifyFallback(false)
        show()
        frames()
        verifyFallback(false)
        panel.input.setText("notes")
        frames()
        verifyFallback(false)
        assertEquals("notes", panel.input.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun appearanceReloadCannotMakeFallbackTransparentOrLoseInput() {
        show()
        frames()
        panel.input.setText("notes")
        controller.pause()
        OmniUiPreferences.write(app, SearchUiPreferences(theme = OmniThemeMode.DARK))
        controller.resume()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (panel.input.currentTextColor != OmniPalette(true).text && System.nanoTime() < deadline) {
            frames()
            Thread.sleep(8)
        }
        assertEquals(OmniPalette(true).text, panel.input.currentTextColor)
        verifyFallback(true)
        assertEquals("notes", panel.input.text.toString())
    }

    @Test fun smallLabelsAndHintUseReadableContrastOnUnblurredSurface() {
        show()
        frames()
        val row = panel.resultHeadingView("本机结果", "1 项匹配") as ViewGroup
        val text = listOf(panel.input.currentHintTextColor, (row.getChildAt(1) as TextView).currentTextColor)
        val surface = Color.luminance(OmniPalette(false).surface)
        for (color in text) {
            val ratio = (surface + .05) / (Color.luminance(color) + .05)
            assertTrue("Small text contrast $ratio", ratio >= 4.5)
        }
    }

    @Test @Config(sdk = [33, 35])
    fun restoreTransparencyOnlyWithActiveBlurAndCoverAgainOnRevocation() {
        show()
        frames()
        verifyFallback(false)
        panel.input.setText("notes")
        SearchBackdropWindowShadow.update(true)
        frames()
        assertTrue(ShadowDialog.getShownDialogs().any {
            it.isShowing && it.window?.attributes?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA
        })
        assertEquals(Color.TRANSPARENT, background)
        SearchBackdropWindowShadow.update(false)
        verifyFallback(false)
        frames()
        verifyFallback(false)
        assertEquals("notes", panel.input.text.toString())
        assertFalse(ShadowDialog.getShownDialogs().any {
            it.isShowing && it.window?.attributes?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA
        })
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}

@Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
class SearchBackdropWindowShadow : ShadowWindowManagerImpl() {
    @Implementation(minSdk = 31) fun isCrossWindowBlurEnabled(): Boolean = available
    @Implementation(minSdk = 31)
    fun addCrossWindowBlurEnabledListener(executor: Executor, listener: Consumer<Boolean>) {
        callback = listener
        executor.execute { listener.accept(available) }
    }
    @Implementation(minSdk = 31)
    fun removeCrossWindowBlurEnabledListener(listener: Consumer<Boolean>) {
        if (callback === listener) callback = null
    }
    companion object {
        private var available = false
        private var callback: Consumer<Boolean>? = null
        fun update(enabled: Boolean) { available = enabled; requireNotNull(callback).accept(enabled) }
        @JvmStatic @Resetter fun resetBackdrop() { available = false; callback = null }
    }
}
