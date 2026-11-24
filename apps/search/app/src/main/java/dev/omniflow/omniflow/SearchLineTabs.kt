package dev.omniflow.omniflow

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Compact labels and a painted underline. Main Search may opt into separate glass surfaces. */
internal class SearchLineTabs(context: Context, private val choices: List<Pair<String, String>>,
                              private val onSelect: (String) -> Unit) : HorizontalScrollView(context) {
    private val strip = Strip(context)
    private val labels = ArrayList<TextView>()
    private var selected = choices.firstOrNull()?.first.orEmpty()
    private var style = SearchProductStyle(context, OmniPalette.current(context).dark, SearchDisplayOptions.peek())
    private var reduceMotion = true
    private var separateGlass = false
    private var blurred = false
    private var animator: ValueAnimator? = null
    private val reveal = Runnable { moveIndicator(false); revealSelected() }
    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = false
        minimumHeight = dp(48)
        addView(strip, ViewGroup.LayoutParams(-2, dp(48)))
        for ((id, title) in choices) {
            val label = TextView(context).apply {
                text = title; gravity = Gravity.CENTER; setSingleLine(true)
                minWidth = dp(48); minimumHeight = dp(48)
                setPadding(dp(10), 0, dp(10), dp(3))
                isClickable = true; isFocusable = true
                contentDescription = "分类：$title"
                setOnClickListener { if (selected != id) onSelect(id) }
            }
            labels.add(label); strip.addView(label, LinearLayout.LayoutParams(-2, -1))
        }
        strip.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            removeCallbacks(reveal); post(reveal)
        }
        updateLabels()
    }
    fun setSeparateGlass(enabled: Boolean) {
        if (separateGlass == enabled) return
        separateGlass = enabled
        labels.forEachIndexed { index, label ->
            label.layoutParams = LinearLayout.LayoutParams(-2, -1).apply {
                marginEnd = if (enabled && index < labels.lastIndex) dp(6) else 0
            }
        }
        updateLabels()
    }
    fun setBlurred(value: Boolean) { if (blurred != value) { blurred = value; updateLabels() } }
    fun glassSurfaces(): List<View> = if (separateGlass) labels.toList() else emptyList()
    fun iconLabels(): List<Pair<String, TextView>> = choices.mapIndexed { i, value -> value.first to labels[i] }
    fun applyStyle(value: SearchProductStyle, reduced: Boolean) {
        style = value; reduceMotion = reduced
        strip.pen.color = style.accent
        updateLabels(); moveIndicator(false)
    }
    fun select(id: String, animate: Boolean = true) {
        if (choices.none { it.first == id }) return
        val changed = selected != id
        selected = id
        updateLabels(); moveIndicator(animate && changed)
        revealSelected()
    }
    private fun updateLabels() {
        choices.forEachIndexed { i, choice ->
            labels[i].apply {
                background = if (separateGlass) style.glass(12, blurred) else null
                isSelected = choice.first == selected
                setTextColor(if (isSelected) style.ink else style.sub)
                textSize = style.sp(12f)
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
    }
    private fun animationsAllowed(): Boolean = !reduceMotion && if (Build.VERSION.SDK_INT >= 26)
        ValueAnimator.areAnimatorsEnabled() else runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(false)
    private fun selectedView(): TextView? = labels.getOrNull(choices.indexOfFirst { it.first == selected })
    private fun moveIndicator(animate: Boolean) {
        val target = selectedView() ?: return
        if (target.width == 0) return
        val left = target.left + dp(10).toFloat()
        val right = target.right - dp(10).toFloat()
        animator?.cancel(); animator = null
        if (animate && animationsAllowed() && strip.rightEdge > strip.leftEdge) {
            val oldLeft = strip.leftEdge; val oldRight = strip.rightEdge
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 120L
                addUpdateListener {
                    val fraction = it.animatedValue as Float
                    strip.leftEdge = oldLeft + (left - oldLeft) * fraction
                    strip.rightEdge = oldRight + (right - oldRight) * fraction
                    strip.invalidate()
                }
                start()
            }
        } else {
            strip.leftEdge = left; strip.rightEdge = right; strip.invalidate()
        }
    }
    private fun revealSelected() {
        val target = selectedView() ?: return
        if (target.width == 0 || width == 0) return
        val x = when {
            target.left < scrollX -> target.left
            target.right > scrollX + width -> target.right - width
            else -> scrollX
        }
        scrollTo(x.coerceAtLeast(0), 0)
    }
    override fun onDetachedFromWindow() {
        animator?.cancel(); removeCallbacks(reveal); super.onDetachedFromWindow()
    }
    private fun dp(n: Int) = OmniNativeUi.dp(context, n)
    private class Strip(context: Context) : LinearLayout(context) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        var leftEdge = 0f
        var rightEdge = 0f
        init { orientation = HORIZONTAL }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (rightEdge > leftEdge) {
                val thickness = OmniNativeUi.dp(context, 2).toFloat()
                canvas.drawRoundRect(leftEdge, height - thickness, rightEdge, height.toFloat(),
                    thickness / 2, thickness / 2, pen)
            }
        }
    }
}
