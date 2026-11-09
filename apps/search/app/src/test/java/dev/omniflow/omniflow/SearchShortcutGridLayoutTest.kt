package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import java.util.concurrent.TimeUnit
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
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/** Actual small-window measurement, shortcut gestures and nested glass surfaces. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w320dp-h480dp-mdpi", shadows = [ScrollGlassWindowManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchShortcutGridLayoutTest {
    private lateinit var controller: ActivityController<ShortcutGridActivity>
    private val activity get() = controller.get()
    private val panel get() = activity.panel
    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(descendants(view.getChildAt(i)))
    }
    private fun measure() {
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 320, 480)
    }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun settle() {
        measure(); idle(180)
        repeat(12) { activity.window.decorView.viewTreeObserver.dispatchOnPreDraw(); idle(16) }
    }
    private fun colors(view: View) = requireNotNull((view.background as GradientDrawable).colors).toList()
    private fun shortcut(title: String, source: String = "支付宝 · 已保存入口", save: Boolean = false): View =
        panel.shortcutCardWithIcon(title, source, "shortcut",
            bindIcon = { activity.iconBinds++ },
            saveLabel = if (save) "添加到快捷入口，以后可直接搜索" else null,
            onSave = if (save) { { activity.saves++ } } else null,
            click = { activity.opens++ }).also { panel.addShortcutCard(it) }

    @Before fun setUp() {
        ScrollGlassWindowManagerShadow.resetScrollGlassState()
        controller = Robolectric.buildActivity(ShortcutGridActivity::class.java).setup().visible()
    }
    @After fun tearDown() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
        ScrollGlassWindowManagerShadow.resetScrollGlassState()
    }

    @Test fun smallScreenHasEqualColumnsAndAnOddHalfWidthCardWithoutChangingApplicationRows() {
        panel.setDisplayOptions(SearchDisplayOptions(textScale = 1.3f))
        val first = shortcut("支付宝扫一扫，识别二维码", save = true)
        val second = shortcut("付款码")
        val third = shortcut("一个名称较长的快捷方式入口", "很长的来源应用名称，需要在卡片内部省略")
        val app = panel.cardWithIcon("普通应用", "原有整行结果", "app") { activity.opens++ }
        panel.results.addView(app)
        val fourth = shortcut("另一组快捷方式")
        measure()
        val pair = first.parent as LinearLayout
        val odd = third.parent as LinearLayout
        assertEquals(4, panel.results.childCount)
        assertSame(pair, second.parent)
        assertTrue(kotlin.math.abs(first.width - second.width) <= 1)
        assertEquals(8, second.left - first.right)
        assertEquals(first.height, second.height)
        assertEquals(first.width, third.width)
        assertTrue(odd.getChildAt(1) is Space)
        assertFalse(odd.getChildAt(1).isClickable)
        assertFalse(odd.isClickable)
        assertNull(odd.background)
        assertSame(panel.results, app.parent)
        assertTrue(app.width > first.width * 1.8f)
        assertNotSame(odd, fourth.parent)
        assertEquals(first.width, fourth.width)

        listOf(first, second, third, fourth).forEach { card ->
            assertTrue(card.width > 0 && card.height > 0)
            val container = card.parent as ViewGroup
            assertTrue(card.left >= 0 && card.right <= container.width)
            descendants(card).filterIsInstance<TextView>().forEach { label ->
                assertTrue("Text must retain width inside the half-column", label.width > 0)
                assertTrue(label.lineCount <= label.maxLines)
            }
        }
        val button = descendants(first).filterIsInstance<ImageButton>().single()
        assertEquals(48, button.width)
        assertEquals(48, button.height)
        assertTrue(button.right <= (button.parent as View).width)
        assertEquals("支付宝扫一扫，识别二维码，添加到快捷入口，以后可直接搜索", button.contentDescription.toString())
    }

    @Test fun leafClickLongPressAndSaveStaySeparateAndTheRowDoesNotAcquireAnAction() {
        val card = shortcut("扫一扫", save = true)
        card.setOnLongClickListener { activity.longPresses++; true }
        measure()
        val row = card.parent as ViewGroup
        val button = descendants(card).filterIsInstance<ImageButton>().single()
        assertTrue(card.performClick())
        assertEquals(1, activity.opens)
        assertTrue(button.performClick())
        assertEquals(1, activity.saves)
        assertEquals(1, activity.opens)
        assertTrue(card.performLongClick())
        assertEquals(1, activity.longPresses)
        assertEquals(1, activity.opens)
        assertFalse(row.performClick())
        assertFalse(row.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.importantForAccessibility)
        val node = card.createAccessibilityNodeInfo()
        assertTrue(node.isClickable)
        assertTrue(node.isLongClickable)
        assertEquals("扫一扫，支付宝 · 已保存入口", node.contentDescription.toString())
        assertEquals(1, activity.iconBinds)
    }

    @Test fun nestedCardsRemainLeavesAndScrollFallbackCoversLateCardsWithoutRebinding() {
        val cards = (0 until 25).map { shortcut("快捷方式 $it") }
        settle()
        val gridRows = (0 until panel.results.childCount).map(panel.results::getChildAt)
        val surfaces = panel.glassSurfaces()
        assertTrue(cards.all { it in surfaces })
        assertTrue(gridRows.none { it in surfaces })
        assertEquals(surfaces.size, surfaces.distinct().size)
        val resting = colors(cards.first())
        val fixed = surfaces.filter { it !in cards }
        val fixedBackgrounds = fixed.associateWith { it.background }
        panel.resultScroll.scrollTo(0, 140)
        ReflectionHelpers.callInstanceMethod<Unit>(panel.viewTreeObserver, "dispatchOnScrollChanged")
        activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(panel.resultScroll.scrollY > 0)
        assertEquals(fixed, panel.glassSurfaces())
        assertTrue(cards.all { colors(it) != resting })
        fixed.forEach { assertSame(fixedBackgrounds[it], it.background) }
        val late = shortcut("滚动时新增的快捷方式")
        assertEquals(colors(cards.first()), colors(late))
        assertEquals(26, activity.iconBinds)
        settle()
        assertTrue((cards + late).all { it in panel.glassSurfaces() })
        assertTrue((cards + late).all { colors(it) == resting })
        assertEquals(26, activity.iconBinds)
        assertEquals(0, activity.opens)
        val shown = ShadowDialog.getShownDialogs().count {
            it.isShowing && it.window?.attributes?.type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA
        }
        assertTrue(shown <= SearchAccessPolicy.MAX_GLASS_WINDOWS)
        panel.clearResults()
        assertTrue(cards.none { it in panel.glassSurfaces() })
        val replacement = shortcut("新搜索结果")
        assertEquals(1, panel.results.childCount)
        assertSame(panel.results.getChildAt(0), replacement.parent)
    }

    @Test fun footerContentDoesNotFillTheOddShortcutCell() {
        val shortcut = shortcut("末尾单项")
        val row = shortcut.parent as ViewGroup
        val footerStart = panel.results.childCount
        panel.message("本次搜索来源说明")
        panel.results.addView(panel.card("在应用中搜索", "选择目标后发送关键词", "search") {})
        assertTrue(row.getChildAt(1) is Space)
        panel.results.removeViews(footerStart, panel.results.childCount - footerStart)
        assertEquals(1, panel.results.childCount)
        assertSame(row, panel.results.getChildAt(0))
        assertSame(shortcut, row.getChildAt(0))
        assertTrue(row.getChildAt(1) is Space)
    }
}

class ShortcutGridActivity : Activity() {
    internal lateinit var panel: FloatingSearchPanel
    private lateinit var glass: SearchComponentGlass
    var opens = 0
    var saves = 0
    var longPresses = 0
    var iconBinds = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        panel = FloatingSearchPanel(this, {}, {}, {}, {})
        setContentView(panel)
        glass = SearchComponentGlass(this, panel, { panel.glassSurfaces() }, panel::setBackgroundBlurEnabled)
        glass.onScrollMotionChanged = panel::setResultMotion
    }
    override fun onResume() { super.onResume(); glass.start() }
    override fun onPause() { glass.stop(); super.onPause() }
}
