package dev.omniflow.omniflow

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Native tokens translated from the supplied Product UI 1.0; no wallpaper/keyboard/sample data. */
internal object SearchProductUi {
    fun glyph(name: String, color: Int): android.graphics.drawable.Drawable =
        if (name in setOf("plus", "copy")) ProductGlyph(name, color) else OmniGlyph(name, color)
    private class ProductGlyph(val name: String, tint: Int) : android.graphics.drawable.Drawable() {
        private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = tint; style = android.graphics.Paint.Style.STROKE; strokeWidth = 1.65f
            strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        override fun draw(canvas: android.graphics.Canvas) {
            val saved = canvas.save()
            val side = minOf(bounds.width(), bounds.height()).toFloat()
            canvas.translate(bounds.left + (bounds.width() - side) / 2f, bounds.top + (bounds.height() - side) / 2f)
            canvas.scale(side / 24f, side / 24f)
            if (name == "plus") {
                canvas.drawLine(12f, 5f, 12f, 19f, pen); canvas.drawLine(5f, 12f, 19f, 12f, pen)
            } else {
                canvas.drawRoundRect(8f, 8f, 20f, 21f, 2f, 2f, pen)
                val path = android.graphics.Path().apply { moveTo(16f, 8f); lineTo(16f, 3f); lineTo(3f, 3f); lineTo(3f, 16f); lineTo(8f, 16f) }
                canvas.drawPath(path, pen)
            }
            canvas.restoreToCount(saved)
        }
        override fun setAlpha(alpha: Int) { pen.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { pen.colorFilter = filter; invalidateSelf() }
        @Deprecated("Opacity is not used") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    fun primary(p: OmniPalette) = Color.parseColor(if (p.dark) "#547b68" else "#376e59")
    fun ink(p: OmniPalette) = Color.parseColor(if (p.dark) "#e3ecee" else "#253b40")
    fun sub(p: OmniPalette) = Color.parseColor(if (p.dark) "#adbec5" else "#5f747b")
    fun page(p: OmniPalette) = Color.parseColor(if (p.dark) "#1c303d" else "#edf4f4")
    fun glass(context: Context, p: OmniPalette, radius: Int = 20,
              prefs: SearchProductPreferences = SearchProductPreferences(), blur: Boolean = false): GradientDrawable {
        val material = SearchProductPolicy.effectiveMaterial(prefs.material, blur)
        val colors = when (material) {
            "thin" -> if (p.dark) listOf("#b8213440", "#7a152733") else listOf("#a3ffffff", "#5cf0f9fd")
            "balanced" -> if (p.dark) listOf("#e323343e", "#a6182a35") else listOf("#c9ffffff", "#80f5fafd")
            else -> if (p.dark) listOf("#fc20313c", "#f7192a36") else listOf("#fafafdff", "#f2eff7fa")
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors.map(Color::parseColor).toIntArray()).apply {
            cornerRadius = dp(context, radius).toFloat()
            setStroke(dp(context, 1), Color.parseColor(if (p.dark) "#24bfd8e5" else "#d9ffffff"))
        }
    }
    fun label(context: Context, text: String, size: Float, p: OmniPalette, muted: Boolean = false): TextView =
        TextView(context).apply { this.text = text; textSize = size; setTextColor(if (muted) sub(p) else ink(p)) }
    fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun button(context: Context, text: String, p: OmniPalette, selected: Boolean = false, action: () -> Unit): Button =
        Button(context).apply {
            this.text = text; textSize = 12f; isAllCaps = false
            minimumHeight = dp(context, 48); minHeight = dp(context, 48)
            minimumWidth = dp(context, 48); minWidth = dp(context, 48)
            setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6))
            setTextColor(if (selected) Color.WHITE else sub(p))
            background = if (selected) OmniNativeUi.background(context, primary(p), 13) else glass(context, p, 13)
            isSelected = selected; setOnClickListener { action() }
        }
    fun header(context: Context, text: String, subtitle: String, p: OmniPalette, back: () -> Unit): View {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(OmniNativeUi.iconButton(context, "back", "返回", p, back), LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)))
        val copy = column(context).apply {
            setPadding(dp(context, 8), dp(context, 6), 0, dp(context, 10))
            addView(label(context, text, 20f, p).apply { setTypeface(null, Typeface.BOLD) })
            if (subtitle.isNotEmpty()) addView(label(context, subtitle, 11f, p, true).apply { setPadding(0, dp(context, 4), 0, 0) })
        }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f)); return row
    }
    fun chips(context: Context, choices: List<Pair<String, String>>, selected: String, p: OmniPalette,
              changed: (String) -> Unit): View {
        val row = LinearLayout(context)
        choices.forEach { (key, name) ->
            row.addView(button(context, name, p, key == selected) { changed(key) },
                LinearLayout.LayoutParams(-2, dp(context, 48)).apply { marginEnd = dp(context, 6) })
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; addView(row, ViewGroup.LayoutParams(-2, -2))
        }
    }
    fun actionRow(context: Context, title: String, subtitle: String, glyph: String, p: OmniPalette,
                  action: () -> Unit): View {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(context, 68)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(25, 90, 130, 115)), glass(context, p, 18), null)
            isFocusable = true; setOnClickListener { action() }
        }
        row.addView(ImageView(context).apply {
            setImageDrawable(SearchProductUi.glyph(glyph, primary(p))); setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(context, 38), dp(context, 38)))
        row.addView(column(context).apply {
            setPadding(dp(context, 8), 0, dp(context, 8), 0)
            addView(label(context, title, 14f, p).apply { setTypeface(null, Typeface.BOLD) })
            addView(label(context, subtitle, 11f, p, true).apply { setPadding(0, dp(context, 4), 0, 0) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(context).apply { setImageDrawable(OmniGlyph("forward", sub(p))); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(context, 14), dp(context, 14)))
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 8) }
        return row
    }
}
