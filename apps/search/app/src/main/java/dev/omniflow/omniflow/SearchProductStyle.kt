package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.*

/** Native translation of Product UI 1.0, not a WebView or the demo's simulated desktop. */
internal class SearchProductStyle(val context: Context, val palette: OmniPalette,
                                 val options: SearchDisplayOptions = SearchDisplayOptions()) {
    val dark get() = palette.dark
    // ── Colors derived from the single palette ──
    val ink get() = palette.text
    val sub get() = palette.textSecondary
    val quiet get() = palette.textMuted
    val accent get() = palette.accent
    val onAccent get() = palette.onAccent
    val line get() = palette.border
    val wash get() = palette.wash
    val screen get() = palette.surface
    val red get() = palette.destructive
    fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun sp(n: Float) = n * options.textScale
    fun glass(radius: Int = 20, blurred: Boolean = false): GradientDrawable {
        val high = options.material == "highcontrast" || !blurred
        val thin = options.material == "thin" && blurred
        // Three-stop gradient for increased depth.
        val top = when {
            dark && high -> "#f020313c"; dark && thin -> "#b8213440"; dark -> "#e323343e"
            high -> "#f0fafcff"; thin -> "#b0ffffff"; else -> "#c9ffffff"
        }
        val mid = when {
            dark && high -> "#e81c2c38"; dark && thin -> "#9a1c2c38"; dark -> "#c81e2f3a"
            high -> "#dafbfdff"; thin -> "#88fafcff"; else -> "#a4fdfeff"
        }
        val bottom = when {
            dark && high -> "#d8192a36"; dark && thin -> "#7a152733"; dark -> "#a6182a35"
            high -> "#c0f0f7fa"; thin -> "#60f4f8fc"; else -> "#80f5fafd"
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor(top), Color.parseColor(mid),
                Color.parseColor(bottom))).apply {
            cornerRadius = dp(radius).toFloat(); setStroke(dp(1), palette.border)
        }
    }
    fun label(value: String, size: Float = 12f, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = sp(size); setTextColor(color)
        typeface = if (bold) OmniTypography.bold else OmniTypography.regular
    }
    /** Label using a named typography level. */
    fun label(value: String, level: OmniTypography.Level, color: Int = ink) = TextView(context).apply {
        text = value; textSize = sp(level.size); setTextColor(color); typeface = level.typeface
    }
    fun card(radius: Int = OmniSpacing.RADIUS_MD) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(OmniSpacing.MD), dp(OmniSpacing.MD), dp(OmniSpacing.MD), dp(OmniSpacing.MD))
        background = glass(radius)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(OmniSpacing.SM) }
    }
    fun button(text: String, primary: Boolean = false, onClick: () -> Unit) = Button(context).apply {
        this.text = text; isAllCaps = false; textSize = sp(OmniTypography.label.size)
        typeface = OmniTypography.label.typeface
        minHeight = dp(48); minimumHeight = dp(48); minWidth = dp(48)
        setPadding(dp(OmniSpacing.MD), dp(OmniSpacing.SM), dp(OmniSpacing.MD), dp(OmniSpacing.SM))
        setTextColor(if (primary) onAccent else ink)
        background = if (primary) OmniNativeUi.background(context, accent, OmniSpacing.RADIUS_SM) else glass(OmniSpacing.RADIUS_SM)
        setOnClickListener { onClick() }
    }
    fun chip(text: String, active: Boolean, onClick: () -> Unit) = button(text, active, onClick).apply {
        isSelected = active; contentDescription = text + if (active) "，已选中" else ""
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(OmniSpacing.XS + 2) }
    }
    fun input(hint: String, text: String = "", limit: Int = 200) = EditText(context).apply {
        this.hint = hint; setText(text); setSingleLine(true); textSize = sp(OmniTypography.body.size)
        setTextColor(ink); setHintTextColor(quiet); background = glass(OmniSpacing.RADIUS_SM)
        setPadding(dp(OmniSpacing.MD), dp(OmniSpacing.SM + 2), dp(OmniSpacing.MD), dp(OmniSpacing.SM + 2))
        minimumHeight = dp(48)
        filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        contentDescription = hint
    }
    fun row(title: String, subtitle: String, glyph: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60); setPadding(dp(OmniSpacing.MD), dp(OmniSpacing.SM + 2), dp(OmniSpacing.MD), dp(OmniSpacing.SM + 2))
            background = glass(OmniSpacing.RADIUS_MD); isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            contentDescription = "$title，$subtitle"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(OmniSpacing.SM) }
        }
        row.addView(ImageView(context).apply {
            setImageDrawable(OmniGlyph(glyph, accent))
            setPadding(dp(OmniSpacing.SM), dp(OmniSpacing.SM), dp(OmniSpacing.SM), dp(OmniSpacing.SM))
            background = OmniNativeUi.background(context, wash, OmniSpacing.RADIUS_SM + 2)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(OmniSpacing.SM + 2), 0, dp(OmniSpacing.SM), 0)
            addView(label(title, OmniTypography.headline, ink))
            addView(label(subtitle, OmniTypography.caption, sub).apply { setPadding(0, dp(OmniSpacing.XS - 1), 0, 0) })
        }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label("›", 20f, quiet))
        return row
    }
    fun heading(title: String, subtitle: String, back: () -> Unit, extra: View? = null): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(OmniSpacing.LG), dp(OmniSpacing.SM + 2), dp(OmniSpacing.LG), dp(OmniSpacing.LG))
            addView(OmniNativeUi.iconButton(context, "back", "返回", palette, back).apply {
                background = glass(OmniSpacing.RADIUS_SM + 4)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(OmniSpacing.SM + 2), 0, dp(OmniSpacing.XS), 0)
                addView(label(title, OmniTypography.display, ink))
                if (subtitle.isNotBlank()) addView(label(subtitle, OmniTypography.caption, sub).apply {
                    setPadding(0, dp(OmniSpacing.XS), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            extra?.let { addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
        }
    }
    /** Real modal. A bounded scroll region preserves access to actions with IME/large text. */
    fun sheet(activity: Activity, title: String, content: LinearLayout,
              requestClose: ((Dialog) -> Unit)? = null, onDismiss: ((Dialog) -> Unit)? = null): Dialog {
        val dialog = object : Dialog(activity) {
            // Both platform back dispatchers cancel the focused dialog after the IME has closed.
            override fun cancel() {
                if (requestClose == null) super.cancel() else requestClose(this)
            }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; background = glass(OmniSpacing.RADIUS_LG)
            setPadding(dp(OmniSpacing.LG), dp(OmniSpacing.SM), dp(OmniSpacing.LG), dp(OmniSpacing.LG))
        }
        val close = OmniNativeUi.iconButton(context, "close", "关闭弹层", palette) { dialog.cancel() }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, OmniTypography.title, ink), LinearLayout.LayoutParams(0, -2, 1f))
            addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        outer.addView(header)
        val scroll = ScrollView(activity).apply { isFillViewport = false; addView(content) }
        outer.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(outer)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setGravity(Gravity.BOTTOM); setDimAmount(.12f)
        }
        dialog.setOnDismissListener { onDismiss?.invoke(dialog) }
        dialog.show()
        val bounds = android.graphics.Rect()
        activity.window.decorView.getWindowVisibleDisplayFrame(bounds)
        val maxHeight = (bounds.height().takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels) * 85 / 100
        outer.measure(View.MeasureSpec.makeMeasureSpec(activity.resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
        val height = outer.measuredHeight.coerceAtMost(maxHeight)
        scroll.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        dialog.window?.setLayout(-1, height)
        return dialog
    }
}
