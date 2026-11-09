package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import dev.omniflow.search.R
import java.util.function.Consumer

/**
 * Bounded blur-only subwindows below the transparent interactive host. Geometry
 * is dirty only after layout, scrolling or a system blur-state change. A caret
 * blink/icon repaint no longer allocates rectangles/maps or queries every card.
 * No screenshot, hidden API, overlay permission or full-screen scrim.
 */
internal class SearchComponentGlass(
    private val owner: Activity,
    private val root: View,
    private val surfaces: () -> List<View>,
    private val onAvailability: (Boolean) -> Unit
) {
    private data class Layer(val dialog: Dialog, val bounds: Rect)
    private val layers = linkedMapOf<View, Layer>()
    private val desired = ArrayList<View>(SearchAccessPolicy.MAX_GLASS_WINDOWS)
    private val desiredBounds = Array(SearchAccessPolicy.MAX_GLASS_WINDOWS) { Rect() }
    private val scratchBounds = Rect()
    private val location = IntArray(2)
    private var started = false
    private var enabled = false
    private var failed = false
    private var dirty = true
    private var firstDraw = true
    private var syncPosted = false
    private var scrolling = false
    private var reportedCount = -1
    private var notified: Boolean? = null
    private var listener: Consumer<Boolean>? = null
    var onScrollMotionChanged: (Boolean) -> Unit = {}
    private val layoutChanged = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }
    private val scrollSettled = Runnable { if (started) setScrolling(false) }
    private val scrollChanged = ViewTreeObserver.OnScrollChangedListener {
        if (started) {
            dirty = true
            setScrolling(true)
            root.removeCallbacks(scrollSettled)
            // Fling frames keep postponing restoration; ACTION_UP alone is not scroll completion.
            root.postDelayed(scrollSettled, 140L)
        }
    }
    private val deferredSync = Runnable {
        syncPosted = false
        if (started) { dirty = true; root.invalidate() }
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (firstDraw) {
            // Draw the usable translucent UI before creating compositor subwindows.
            firstDraw = false
            requestNextSync()
        } else if (dirty) sync()
        true
    }
    var status: String = "半透明组件回退"
        private set

    fun start() {
        if (started) return
        started = true
        dirty = true
        firstDraw = true
        if (Build.VERSION.SDK_INT < 31) { notify(false); return }
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
        root.viewTreeObserver.addOnGlobalLayoutListener(layoutChanged)
        root.viewTreeObserver.addOnScrollChangedListener(scrollChanged)
        val changed = Consumer<Boolean> { available ->
            if (!started) return@Consumer
            enabled = available
            dirty = true
            if (!available) { clear(); notify(false) }
            root.invalidate()
        }
        listener = changed
        try {
            owner.windowManager.addCrossWindowBlurEnabledListener(owner.mainExecutor, changed)
            enabled = owner.windowManager.isCrossWindowBlurEnabled
        } catch (_: RuntimeException) { enabled = false }
        root.invalidate()
    }

    fun stop() {
        if (!started) return
        started = false
        root.removeCallbacks(deferredSync)
        root.removeCallbacks(scrollSettled)
        syncPosted = false
        if (root.viewTreeObserver.isAlive) {
            root.viewTreeObserver.removeOnPreDrawListener(preDraw)
            root.viewTreeObserver.removeOnGlobalLayoutListener(layoutChanged)
            root.viewTreeObserver.removeOnScrollChangedListener(scrollChanged)
        }
        if (Build.VERSION.SDK_INT >= 31) listener?.let {
            runCatching { owner.windowManager.removeCrossWindowBlurEnabledListener(it) }
        }
        listener = null
        clear()
        notify(false)
        setScrolling(false)
    }

    private fun setScrolling(value: Boolean) {
        if (scrolling == value) return
        scrolling = value
        onScrollMotionChanged(value)
        if (started) { dirty = true; root.invalidate() }
    }

    private fun requestNextSync() {
        if (started && !syncPosted) {
            syncPosted = true
            root.postOnAnimation(deferredSync)
        }
    }
    private fun notify(value: Boolean) {
        if (notified != value) { notified = value; onAvailability(value) }
    }
    private fun clear() {
        layers.values.forEach { runCatching { it.dialog.dismiss() } }
        layers.clear()
        desired.clear()
        reportedCount = -1
    }
    private fun visibleBounds(view: View): Boolean {
        if (!view.isShown || !view.isAttachedToWindow) return false
        if (!view.getLocalVisibleRect(scratchBounds) || scratchBounds.isEmpty) return false
        view.getLocationOnScreen(location)
        scratchBounds.offset(location[0], location[1])
        return true
    }
    private fun sync() {
        if (!started || owner.isFinishing || owner.isDestroyed) return
        dirty = false
        if (Build.VERSION.SDK_INT < 31 || !enabled || failed) {
            if (layers.isNotEmpty()) clear()
            status = if (failed) "局部模糊被系统拒绝；组件使用半透明回退" else "系统模糊不可用；组件使用半透明回退"
            notify(false)
            return
        }
        val token = owner.window.decorView.windowToken ?: run { dirty = true; return }
        desired.clear()
        var created = 0
        var needsMore = false
        try {
            for (view in surfaces()) {
                if (desired.size >= SearchAccessPolicy.MAX_GLASS_WINDOWS) break
                if (!visibleBounds(view)) continue
                desiredBounds[desired.size].set(scratchBounds)
                desired.add(view)
            }
            // Dismiss stale windows BEFORE creating replacements; the cap is never exceeded.
            val iterator = layers.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in desired) {
                    runCatching { entry.value.dialog.dismiss() }
                    iterator.remove()
                }
            }
            for (index in desired.indices) {
                val view = desired[index]
                val bounds = desiredBounds[index]
                var layer = layers[view]
                if (layer == null) {
                    // Only missing layers are staged; existing geometry stays in the current frame.
                    if (created >= 2) { needsMore = true; continue }
                    val dialog = Dialog(owner, R.style.SearchGlassComponentWindow)
                    dialog.setCancelable(false)
                    dialog.setContentView(View(owner).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    })
                    val window = requireNotNull(dialog.window)
                    window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA)
                    window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                        WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.decorView.setPadding(0, 0, 0, 0)
                    window.setBackgroundDrawable(GradientDrawable().apply {
                        setColor(Color.argb(1, 128, 128, 128))
                        cornerRadius = (view.background as? GradientDrawable)?.cornerRadius
                            ?: dp(18).toFloat()
                    })
                    window.setBackgroundBlurRadius(dp(20))
                    window.attributes = window.attributes.apply {
                        this.token = token
                        gravity = Gravity.TOP or Gravity.LEFT
                        x = bounds.left; y = bounds.top
                        width = bounds.width(); height = bounds.height()
                        dimAmount = 0f; windowAnimations = 0
                        setFitInsetsTypes(0)
                    }
                    layer = Layer(dialog, Rect(bounds))
                    layers[view] = layer
                    dialog.show()
                    created++
                } else if (layer.bounds != bounds) {
                    val window = requireNotNull(layer.dialog.window)
                    window.attributes = window.attributes.apply {
                        x = bounds.left; y = bounds.top
                        width = bounds.width(); height = bounds.height()
                    }
                    layer.bounds.set(bounds)
                }
            }
            if (reportedCount != layers.size) {
                reportedCount = layers.size
                status = "已提交 ${layers.size} 个局部模糊表面；实际效果依设备支持"
            }
            notify(layers.isNotEmpty())
            if (needsMore) requestNextSync()
        } catch (_: RuntimeException) {
            failed = true
            clear()
            status = "局部模糊创建失败；组件使用半透明回退"
            notify(false)
        }
    }
    private fun dp(value: Int) = (value * owner.resources.displayMetrics.density + .5f).toInt()
}
