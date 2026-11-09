package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.RealObject
import org.robolectric.annotation.Resetter
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Real ScrollView/observer/Panel/Glass integration. Window calls are counted, not device frame times. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi", shadows = [ScrollGlassWindowManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchResultScrollGlassTest {
    private lateinit var controller: ActivityController<ScrollGlassActivity>
    private val activity get() = controller.get()
    private val panel get() = activity.panel
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun preDraw() { activity.window.decorView.viewTreeObserver.dispatchOnPreDraw() }
    private fun settle() { idle(180); repeat(12) { preDraw(); idle(16) } }
    private fun scroll(y: Int) {
        panel.resultScroll.scrollTo(0, y)
        // Dispatch the real framework observer, just as a traversal does after ScrollView moves.
        ReflectionHelpers.callInstanceMethod<Unit>(panel.viewTreeObserver, "dispatchOnScrollChanged")
        preDraw()
    }
    private fun mediaWindows() = ShadowDialog.getShownDialogs().filter {
        it.isShowing && it.window?.attributes?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA
    }
    private fun fixed() = panel.glassSurfaces().filter { it.tag != "glass_result" }
    private fun colors(view: View) = requireNotNull((view.background as GradientDrawable).colors).toList()

    @Before fun setUp() {
        ScrollGlassWindowManagerShadow.resetScrollGlassState()
        controller = Robolectric.buildActivity(ScrollGlassActivity::class.java).setup().visible()
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 360, 640)
        settle()
        assertTrue(panel.results.height > panel.resultScroll.height)
    }
    @After fun tearDown() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
        ScrollGlassWindowManagerShadow.resetScrollGlassState()
    }

    @Test fun scrollAndFlingKeepFixedGlassAndRestoreRowsAfterMotionWithoutRebindingIcons() {
        val first = panel.results.getChildAt(0)
        val rowIcon = (first as ViewGroup).getChildAt(0) as ImageView
        val originalIcon = rowIcon.drawable
        val restingColors = colors(first)
        val fixedViews = fixed()
        val fixedBackgrounds = fixedViews.associateWith { it.background }
        val bindCount = activity.iconBinds
        scroll(100)
        assertTrue(panel.resultScroll.scrollY > 0)
        assertEquals(fixedViews, panel.glassSurfaces())
        assertNotEquals(restingColors, colors(first))
        fixedViews.forEach { assertSame(fixedBackgrounds[it], it.background) }
        assertSame(originalIcon, rowIcon.drawable)
        assertEquals(bindCount, activity.iconBinds)

        idle(100)
        scroll(180) // Inertial movement keeps the same motion interval alive.
        val added = activity.addRow("late result")
        assertEquals(colors(first), colors(added))
        idle(100)
        assertEquals(fixedViews, panel.glassSurfaces())
        assertEquals(listOf(true), activity.motion.takeLast(1))
        settle()
        assertTrue(panel.glassSurfaces().contains(first))
        assertTrue(panel.glassSurfaces().contains(added))
        assertEquals(restingColors, colors(first))
        assertEquals(restingColors, colors(added))
        assertSame(originalIcon, rowIcon.drawable)
        assertEquals(bindCount + 1, activity.iconBinds)
        assertEquals(0, activity.launches)
    }

    @Test fun pauseCancelsIdleRestorationAndResumeDoesNotReuseTheOldTimer() {
        scroll(120)
        assertEquals(true, activity.motion.last())
        controller.pause()
        assertEquals(false, activity.motion.last())
        val callbacks = activity.motion.size
        ScrollGlassWindowManagerShadow.mediaAdds = 0
        idle(400); preDraw()
        assertEquals(callbacks, activity.motion.size)
        assertEquals(0, ScrollGlassWindowManagerShadow.mediaAdds)
        assertTrue(mediaWindows().isEmpty())

        controller.resume()
        settle()
        assertTrue(panel.glassSurfaces().any { it.tag == "glass_result" })
        scroll(240)
        assertEquals(true, activity.motion.last())
        idle(100)
        assertTrue(panel.glassSurfaces().none { it.tag == "glass_result" })
        settle()
        assertEquals(false, activity.motion.last())
        assertEquals(0, activity.launches)
    }

    @Test fun movingRowsDoNotSubmitPerFrameMediaWindowUpdatesAndIdleCreationStaysBounded() {
        assertTrue("Fixture must create actual blur Dialog windows", mediaWindows().isNotEmpty())
        assertTrue(mediaWindows().size <= SearchAccessPolicy.MAX_GLASS_WINDOWS)
        scroll(80)
        val fixedCount = fixed().size
        assertTrue(mediaWindows().size <= fixedCount)
        ScrollGlassWindowManagerShadow.mediaUpdates = 0
        ScrollGlassWindowManagerShadow.mediaAdds = 0
        for (position in listOf(100, 140, 180, 220)) scroll(position)
        assertEquals("No moving result subwindow should be relaid out", 0, ScrollGlassWindowManagerShadow.mediaUpdates)
        assertEquals("Continuous motion must not recreate result windows", 0, ScrollGlassWindowManagerShadow.mediaAdds)
        idle(150)
        // Restoring real windows remains staged by the existing two-per-sync budget.
        repeat(12) {
            val before = ScrollGlassWindowManagerShadow.mediaAdds
            preDraw()
            assertTrue(ScrollGlassWindowManagerShadow.mediaAdds - before <= 2)
            assertTrue(mediaWindows().size <= SearchAccessPolicy.MAX_GLASS_WINDOWS)
            idle(16)
        }
        assertTrue(ScrollGlassWindowManagerShadow.mediaAdds > 0)
        assertTrue(mediaWindows().size > fixedCount)
    }
}

class ScrollGlassActivity : Activity() {
    internal lateinit var panel: FloatingSearchPanel
    private lateinit var glass: SearchComponentGlass
    val motion = mutableListOf<Boolean>()
    var iconBinds = 0
    var launches = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        panel = FloatingSearchPanel(this, {}, {}, {}, {})
        repeat(24) { addRow("result $it") }
        setContentView(panel)
        glass = SearchComponentGlass(this, panel, { panel.glassSurfaces() }, panel::setBackgroundBlurEnabled)
        glass.onScrollMotionChanged = { motion += it; panel.setResultMotion(it) }
    }
    internal fun addRow(name: String): View = panel.cardWithIcon(name, "fixture", "app",
        bindIcon = { iconBinds++ }) { launches++ }.also { panel.results.addView(it) }
    override fun onResume() { super.onResume(); glass.start() }
    override fun onPause() { glass.stop(); super.onPause() }
}

@Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
class ScrollGlassWindowManagerShadow : ShadowWindowManagerImpl() {
    @RealObject private lateinit var actual: WindowManager
    @Implementation fun isCrossWindowBlurEnabled(): Boolean = true
    @Implementation fun addCrossWindowBlurEnabledListener(executor: Executor, listener: Consumer<Boolean>) {
        executor.execute { listener.accept(true) }
    }
    @Implementation fun removeCrossWindowBlurEnabledListener(listener: Consumer<Boolean>) = Unit
    @Implementation override fun addView(view: View, params: ViewGroup.LayoutParams) {
        if ((params as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA) mediaAdds++
        super.addView(view, params)
    }
    @Implementation fun updateViewLayout(view: View, params: ViewGroup.LayoutParams) {
        if ((params as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA) mediaUpdates++
        Shadow.directlyOn<Unit>(actual, "android.view.WindowManagerImpl", "updateViewLayout",
            ClassParameter.from(View::class.java, view), ClassParameter.from(ViewGroup.LayoutParams::class.java, params))
    }
    companion object {
        var mediaAdds = 0
        var mediaUpdates = 0
        @JvmStatic @Resetter fun resetScrollGlassState() { mediaAdds = 0; mediaUpdates = 0 }
    }
}
