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
import android.widget.*

/** v0.12-native presentation helpers; no HTML, mock data, remote icons or side effects. */
internal class HomeUi(private val context: Context, val palette: OmniPalette) {
    fun dp(value: Int) = OmniNativeUi.dp(context, value)
    fun text(value: String, sp: Float = 14f, muted: Boolean = false): TextView =
        OmniNativeUi.label(context, value, sp, if (muted) palette.secondary else palette.text).apply {
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }
    fun vertical() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun card(): LinearLayout = vertical().apply {
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = OmniNativeUi.background(context, palette.panel, 18, palette.line)
    }
    fun action(label: String, primary: Boolean = false, onClick: () -> Unit): TextView = text(label, 13f).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); isFocusable = true
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(if (primary) palette.panel else palette.text)
        background = OmniNativeUi.background(context, if (primary) palette.accent else palette.wash, 12, palette.line)
        setOnClickListener { onClick() }
    }
    fun section(label: String) = text(label, 12f, true).apply { setPadding(dp(2), dp(18), 0, dp(10)) }
    fun icon(glyph: String, size: Int = 24) = ImageView(context).apply {
        setImageDrawable(HomeGlyph(glyph, palette.accent)); contentDescription = null
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun tile(label: String, glyph: String, enabled: Boolean = true, onClick: () -> Unit): View = vertical().apply {
        gravity = Gravity.CENTER; minimumHeight = dp(82); isFocusable = enabled
        setPadding(dp(2), dp(8), dp(2), dp(8))
        val mark = FrameLayout(context).apply {
            background = OmniNativeUi.background(context, palette.panel, 16, palette.line)
            addView(icon(glyph), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        addView(mark, LinearLayout.LayoutParams(dp(46), dp(46)))
        addView(text(label, 12f).apply {
            gravity = Gravity.CENTER; maxLines = 2; setPadding(0, dp(6), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentDescription = if (enabled) label else "$label，尚未接入"
        isEnabled = enabled; alpha = if (enabled) 1f else .48f
        if (enabled) setOnClickListener { onClick() }
    }
    fun grid(items: List<View>, columns: Int): LinearLayout = vertical().apply {
        items.chunked(columns).forEach { chunk ->
            addView(row().apply {
                chunk.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
                repeat(columns - chunk.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            })
        }
    }
    fun preview(columns: Int, clock: Boolean): View = card().apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.accentSoft, palette.screen)).apply { cornerRadius = dp(18).toFloat() }
        if (clock) addView(TextClock(context).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"; textSize = 27f; setTextColor(palette.text)
        })
        addView(text("卡片与组件区域", 12f, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12))
            background = OmniNativeUi.background(context, palette.accentSoft, 10, palette.line)
        }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(10); bottomMargin = dp(10) })
        repeat(2) { addView(row().apply {
            repeat(columns) { addView(View(context).apply {
                background = OmniNativeUi.background(context, palette.panel, 8, palette.strongLine)
            }, LinearLayout.LayoutParams(0, dp(28), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }) }
        }) }
    }
    fun listRow(title: String, detail: String, glyph: String, click: () -> Unit): View = row().apply {
        minimumHeight = dp(68); setPadding(dp(12), dp(8), dp(8), dp(8))
        background = OmniNativeUi.background(context, palette.panel, 14, palette.line)
        addView(icon(glyph), LinearLayout.LayoutParams(dp(27), dp(27)))
        addView(vertical().apply {
            addView(text(title, 14f).apply { setTypeface(null, Typeface.BOLD) })
            if (detail.isNotBlank()) addView(text(detail, 12f, true))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        addView(icon("forward", 16)); isFocusable = true; setOnClickListener { click() }
    }
    fun sheet(activity: Activity, title: String, rows: List<Pair<String, () -> Unit>>, description: String = ""): Dialog {
        val dialog = Dialog(activity)
        val box = vertical().apply {
            setPadding(dp(18), dp(16), dp(18), dp(20))
            background = OmniNativeUi.background(context, palette.panel, 24)
        }
        box.addView(row().apply {
            addView(text(title, 18f).apply { setTypeface(null, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(OmniNativeUi.iconButton(context, "close", "关闭", palette) { dialog.dismiss() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        })
        val scroll = ScrollView(context)
        val content = vertical()
        if (description.isNotBlank()) content.addView(text(description, 13f, true).apply { setPadding(0, dp(8), 0, dp(14)) })
        rows.forEach { (label, run) -> content.addView(action(label) { dialog.dismiss(); run() },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }) }
        scroll.addView(content)
        box.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(box)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.38f)
        }
        dialog.setOnShowListener {
            val max = (context.resources.displayMetrics.heightPixels * .8f).toInt()
            box.post { if (box.height > max) {
                val head = box.getChildAt(0).height + box.paddingTop + box.paddingBottom
                scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply { height = (max - head).coerceAtLeast(dp(100)) }
            } }
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return dialog
    }
}

/** Only Home-specific glyphs; the shared Router icon pack is not changed. */
private class HomeGlyph(private val name: String, color: Int) : android.graphics.drawable.Drawable() {
    private val fallback = OmniGlyph(name, color)
    private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = android.graphics.Paint.Style.STROKE; strokeWidth = 1.7f
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    override fun draw(canvas: android.graphics.Canvas) {
        if (name !in setOf("folder", "puzzle")) { fallback.bounds = bounds; fallback.draw(canvas); return }
        val saved = canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        val p = android.graphics.Path()
        if (name == "folder") {
            p.moveTo(3f,7f); p.quadTo(3f,5f,5f,5f); p.lineTo(10f,5f); p.lineTo(12f,7f)
            p.lineTo(19f,7f); p.quadTo(21f,7f,21f,9f); p.lineTo(21f,19f); p.lineTo(3f,19f); p.close()
        } else {
            p.moveTo(8f,3f); p.lineTo(4f,3f); p.lineTo(4f,9f); p.cubicTo(9f,6f,9f,18f,4f,15f)
            p.lineTo(4f,21f); p.lineTo(10f,21f); p.cubicTo(7f,16f,19f,16f,16f,21f)
            p.lineTo(21f,21f); p.lineTo(21f,15f); p.cubicTo(16f,18f,16f,6f,21f,9f)
            p.lineTo(21f,3f); p.lineTo(15f,3f); p.cubicTo(18f,8f,5f,8f,8f,3f); p.close()
        }
        canvas.drawPath(p,pen); canvas.restoreToCount(saved)
    }
    override fun setAlpha(alpha: Int) { pen.alpha = alpha; fallback.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { pen.colorFilter = filter; fallback.colorFilter = filter; invalidateSelf() }
    @Deprecated("Unused opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
