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
internal class SearchProductStyle(val context: Context, val dark: Boolean,
                                 val options: SearchDisplayOptions = SearchDisplayOptions()) {
    private fun color(day: String, night: String) = Color.parseColor(if (dark) night else day)
    val ink = color("#253b40", "#e3ecee")
    val sub = color("#5f747b", "#adbec5")
    val quiet = color("#7e8f95", "#829ba5")
    val accent = color("#376e59", "#547b68")
    val onAccent = Color.parseColor("#f7fcf9")
    val line = color("#eaffffff", "#32bfd8e5")
    val wash = color("#5ed8e7e0", "#16b9e6ca")
    val screen = color("#edf1f3", "#1c303d")
    val red = color("#a34f48", "#f0aaa1")
    fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun sp(n: Float) = n * options.textScale
    fun glass(radius: Int = 20, blurred: Boolean = false): GradientDrawable {
        val high = options.material == "highcontrast" || !blurred
        val thin = options.material == "thin" && blurred
        val top = when {
            dark && high -> "#fc20313c"; dark && thin -> "#b8213440"; dark -> "#e323343e"
            high -> "#f5fafdff"; thin -> "#a3ffffff"; else -> "#c9ffffff"
        }
        val bottom = when {
            dark && high -> "#f7192a36"; dark && thin -> "#7a152733"; dark -> "#a6182a35"
            high -> "#e8eff7fa"; thin -> "#5cf0f9fd"; else -> "#80f5fafd"
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(top), Color.parseColor(bottom))).apply {
            cornerRadius = dp(radius).toFloat(); setStroke(dp(1), line)
        }
    }
    fun label(value: String, size: Float = 12f, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = sp(size); setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
    }
    fun card(radius: Int = 20) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(13), dp(14), dp(13))
        background = glass(radius)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }
    fun button(text: String, primary: Boolean = false, onClick: () -> Unit) = Button(context).apply {
        this.text = text; isAllCaps = false; textSize = sp(12f)
        minHeight = dp(48); minimumHeight = dp(48); minWidth = dp(48)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        setTextColor(if (primary) onAccent else ink)
        background = if (primary) OmniNativeUi.background(context, accent, 13) else glass(13)
        setOnClickListener { onClick() }
    }
    fun chip(text: String, active: Boolean, onClick: () -> Unit) = button(text, active, onClick).apply {
        isSelected = active; contentDescription = text + if (active) "，已选中" else ""
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
    }
    fun input(hint: String, text: String = "", limit: Int = 200) = EditText(context).apply {
        this.hint = hint; setText(text); setSingleLine(true); textSize = sp(13f)
        setTextColor(ink); setHintTextColor(quiet); background = glass(13)
        setPadding(dp(12), dp(10), dp(12), dp(10)); minimumHeight = dp(48)
        filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        contentDescription = hint
    }
    fun row(title: String, subtitle: String, glyph: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68); setPadding(dp(12), dp(11), dp(12), dp(11))
            background = glass(17); isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            contentDescription = "$title，$subtitle"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        }
        row.addView(ImageView(context).apply {
            setImageDrawable(OmniGlyph(glyph, accent)); setPadding(dp(8), dp(8), dp(8), dp(8))
            background = OmniNativeUi.background(context, wash, 12)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(39), dp(39)))
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(8), 0)
            addView(label(title, 13f, bold = true))
            addView(label(subtitle, 11f, sub).apply { setPadding(0, dp(3), 0, 0) })
        }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label("›", 20f, quiet))
        return row
    }
    fun heading(title: String, subtitle: String, back: () -> Unit, extra: View? = null): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(14))
            addView(OmniNativeUi.iconButton(context, "back", "返回", OmniPalette(dark), back).apply {
                background = glass(14)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(4), 0)
                addView(label(title, 20f, bold = true))
                if (subtitle.isNotBlank()) addView(label(subtitle, 11f, sub).apply { setPadding(0, dp(4), 0, 0) })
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
            orientation = LinearLayout.VERTICAL; background = glass(24)
            setPadding(dp(14), dp(8), dp(14), dp(14))
        }
        val close = OmniNativeUi.iconButton(context, "close", "关闭弹层", OmniPalette(dark)) { dialog.cancel() }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, 18f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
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
