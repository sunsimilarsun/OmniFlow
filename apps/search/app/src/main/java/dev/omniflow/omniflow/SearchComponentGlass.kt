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
 * Bounded blur-only application subwindows BELOW the transparent, interactive host.
 * Unlike RenderEffect on a card, this uses cross-window background blur without
 * blurring text. No screenshot, hidden API, overlay permission or full-screen scrim.
 * OEM rendering/IME/compositor acceptance still needs device verification.
 */
internal class SearchComponentGlass(
    private val owner: Activity,
    private val root: View,
    private val surfaces: () -> List<View>,
    private val onAvailability: (Boolean) -> Unit
) {
    private data class Layer(val dialog: Dialog, var bounds: Rect)
    private val layers = linkedMapOf<View, Layer>()
    private var started = false
    private var enabled = false
    private var failed = false
    private var notified: Boolean? = null
    private var listener: Consumer<Boolean>? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener { sync(); true }
    var status: String = "半透明组件回退"
        private set

    fun start() {
        if (started) return
        started = true
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
        if (Build.VERSION.SDK_INT < 31) { notify(false); return }
        val changed = Consumer<Boolean> { available ->
            enabled = available
            if (!available) clear()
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
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(preDraw)
        if (Build.VERSION.SDK_INT >= 31) listener?.let {
            runCatching { owner.windowManager.removeCrossWindowBlurEnabledListener(it) }
        }
        listener = null
        clear()
        notify(false)
    }

    private fun notify(value: Boolean) {
        if (notified != value) { notified = value; onAvailability(value) }
    }
    private fun clear() {
        layers.values.forEach { runCatching { it.dialog.dismiss() } }
        layers.clear()
    }
    private fun visibleBounds(view: View): Rect? {
        if (!view.isShown || !view.isAttachedToWindow) return null
        val rect = Rect()
        if (!view.getLocalVisibleRect(rect) || rect.isEmpty) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        rect.offset(location[0], location[1])
        return rect
    }
    private fun sync() {
        if (!started || owner.isFinishing || owner.isDestroyed) return
        if (Build.VERSION.SDK_INT < 31 || !enabled || failed) {
            clear()
            status = if (failed) "局部模糊被系统拒绝；组件使用半透明回退" else "系统模糊不可用；组件使用半透明回退"
            notify(false)
            return
        }
        val token = owner.window.decorView.windowToken ?: return
        val desired = surfaces().mapNotNull { view -> visibleBounds(view)?.let { view to it } }
            .take(SearchAccessPolicy.MAX_GLASS_WINDOWS).toMap()
        layers.keys.filter { it !in desired }.forEach { stale ->
            layers.remove(stale)?.let { runCatching { it.dialog.dismiss() } }
        }
        try {
            for ((view, bounds) in desired) {
                var layer = layers[view]
                if (layer == null) {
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
                        // Follow each painted surface, including the smaller scope chips.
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
                    // Register before show so a failed show is also cleaned up.
                    layer = Layer(dialog, Rect(bounds))
                    layers[view] = layer
                    dialog.show()
                } else if (layer.bounds != bounds) {
                    val window = requireNotNull(layer.dialog.window)
                    window.attributes = window.attributes.apply {
                        x = bounds.left; y = bounds.top
                        width = bounds.width(); height = bounds.height()
                    }
                    layer.bounds = Rect(bounds)
                }
            }
            status = "已提交 ${layers.size} 个局部模糊表面；实际效果依设备支持"
            notify(layers.isNotEmpty())
        } catch (_: RuntimeException) {
            failed = true
            clear()
            status = "局部模糊创建失败；组件使用半透明回退"
            notify(false)
        }
    }
    private fun dp(value: Int) = (value * owner.resources.displayMetrics.density + .5f).toInt()
}
