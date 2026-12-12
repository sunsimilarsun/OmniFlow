package dev.omniflow.home

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.roundToInt

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal typealias LineParams = LinearLayout.LayoutParams
internal typealias BoxParams = FrameLayout.LayoutParams

internal fun Tool?.art(): Int = when (this) {
    null -> R.drawable.ic_clock
    Tool.SEARCH -> R.drawable.ic_search
    Tool.BROWSER -> R.drawable.ic_browser
    Tool.TODO -> R.drawable.ic_todo
    Tool.NOTES -> R.drawable.ic_notes
    Tool.RSS -> R.drawable.ic_rss
    Tool.MEDIA -> R.drawable.ic_media
    Tool.AI -> R.drawable.ic_ai
    Tool.ACTIONS -> R.drawable.ic_actions
}

internal enum class Style { PRIMARY, SOFT, PLAIN, WHITE, DELETE }

internal class Ui(val context: Context) {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt()
    fun paint(day: String, dark: String = day) = Color.parseColor(if (night) dark else day)
    val paper = paint("#F5F6F1", "#10201C")
    val white = paint("#FFFFFF", "#1B322A")
    val ink = paint("#19352D", "#ECF5EC")
    val muted = paint("#52665D", "#B8CCC0")
    val green = paint("#15573F", "#A1DFC0")
    val primary = paint("#16573F", "#216947")
    val soft = paint("#E2EFE5", "#274E3E")
    val line = paint("#DFE6DE", "#395548")
    val danger = paint("#963D25", "#FFC0A8")
    val alert = paint("#FFF0E6", "#462A20")
    val slim get() = context.resources.configuration.screenWidthDp < 380

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun label(value: String, size: Int = 15, color: Int = ink, bold: Boolean = false, lines: Int = 1) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            if (lines > 1) setLineSpacing(dp(2).toFloat(), 1f)
        }

    fun icon(resource: Int, tint: Int? = null) = ImageView(context).apply {
        setImageResource(resource)
        if (tint != null) imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    fun rounded(color: Int, radius: Int = 16, stroke: Int? = null, width: Int = 1) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(width), stroke)
        }

    fun surface(view: View, fill: Int, radius: Int = 16, stroke: Int? = null, interactive: Boolean = true) {
        val shape = rounded(fill, radius, stroke)
        if (!interactive) {
            view.background = shape
            return
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(fill, radius, paint("#548EC3", "#A5D8FF"), 2))
            addState(intArrayOf(), shape)
        }
        view.background = RippleDrawable(ColorStateList.valueOf(0x242A9170), states, rounded(Color.WHITE, radius))
        view.isFocusable = true
    }

    fun action(title: String, style: Style = Style.PLAIN, key: String, enabled: Boolean = true,
               onTap: () -> Unit): Button = Button(context, null, 0).apply {
        text = title
        tag = key
        isAllCaps = false
        textSize = (if (slim) 13 else 14).toFloat()
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val padding = dp(if (slim) 10 else 13)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPaddingRelative(padding, dp(6), padding, dp(6))
        val (bg, fg) = when (style) {
            Style.PRIMARY -> primary to Color.WHITE
            Style.PLAIN -> Color.TRANSPARENT to green
            Style.SOFT -> soft to green
            Style.WHITE -> white to ink
            Style.DELETE -> alert to danger
        }
        surface(this, bg, 14, if (style == Style.WHITE) line else null)
        setTextColor(fg)
        isEnabled = enabled
        if (!enabled) alpha = .38f
        setOnClickListener { onTap() }
    }

    fun symbol(resource: Int, title: String, key: String, enabled: Boolean = true, color: Int = green,
               onTap: () -> Unit) = ImageButton(context, null, 0).apply {
        tag = key
        contentDescription = title
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        surface(this, Color.TRANSPARENT, 15)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        isEnabled = enabled
        if (!enabled) alpha = .28f
        setOnClickListener { onTap() }
    }

    fun spaced(parent: LinearLayout, height: Int = 10) {
        parent.addView(View(context), LineParams(1, dp(height)))
    }
    fun block(parent: LinearLayout, view: View, space: Int = 0, height: Int = WRAP) {
        parent.addView(view, LineParams(MATCH, height).apply { topMargin = dp(space) })
    }
    fun flex(parent: LinearLayout, view: View, weight: Float = 1f, gap: Int = 0, height: Int = WRAP) {
        parent.addView(view, LineParams(0, height, weight).apply { marginStart = dp(gap) })
    }
    fun square(parent: LinearLayout, view: View, size: Int, gap: Int = 0) {
        parent.addView(view, LineParams(dp(size), dp(size)).apply { marginEnd = dp(gap) })
    }

    fun badge(tool: Tool?, size: Int = 38): ImageView {
        val (background, glyph) = when (tool) {
            Tool.TODO -> paint("#237354") to Color.WHITE
            Tool.NOTES -> paint("#F8E8BB") to paint("#815208")
            Tool.RSS -> paint("#FDE6CE") to paint("#A54A27")
            Tool.BROWSER -> paint("#DEEBF6") to paint("#235E87")
            Tool.MEDIA -> paint("#194B3F") to paint("#F3D897")
            Tool.AI -> paint("#EAE4F9") to paint("#61428F")
            Tool.ACTIONS -> paint("#F7E6E5") to paint("#904038")
            else -> soft to green
        }
        return icon(tool.art(), glyph).apply {
            this.background = rounded(background, size / 3)
            val inset = dp(size / 5)
            setPadding(inset, inset, inset, inset)
        }
    }

    fun clock(narrow: Boolean): View {
        val box = FrameLayout(context).apply {
            background = rounded(paint("#E4EFE2", "#172F46"), 20)
            clipToOutline = true
            tag = "card-clock"
        }
        box.addView(icon(R.drawable.scene).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
            BoxParams(MATCH, MATCH))
        val fog = paint("#E4EFE2", "#172F46")
        box.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(fog, fog and 0x00FFFFFF or 0xC0000000.toInt(), fog and 0x00FFFFFF, fog and 0x00FFFFFF))
        }, BoxParams(MATCH, MATCH))
        val times = column().apply {
            val inset = dp(if (narrow) 10 else 21)
            setPaddingRelative(inset, dp(16), dp(5), dp(16))
            gravity = Gravity.CENTER_VERTICAL
        }
        fun live(time: String, size: Int) = TextClock(context).apply {
            format12Hour = time
            format24Hour = time
            textSize = size.toFloat()
            setTextColor(paint("#163E32", "#FFF6E7"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            if (size >= 27) letterSpacing = -.055f
        }
        block(times, live("HH:mm", if (narrow) 27 else if (slim) 45 else 53))
        block(times, live(if (narrow) "M月d日" else "M月d日  EEEE", if (narrow) 12 else 14), 5)
        box.addView(times, BoxParams(MATCH, MATCH))
        box.minimumHeight = dp(if (narrow) 134 else 150)
        return box
    }

    fun shortcut(card: QuickCard, narrow: Boolean, missing: Boolean, tap: (() -> Unit)?): View {
        val tool = card.tool ?: return clock(narrow)
        val (fill, tone, hint) = when {
            missing -> Triple(alert, danger, danger)
            tool == Tool.RSS -> Triple(paint("#FFF1DC", "#422F27"), paint("#513321", "#FFF1E0"), paint("#88512A", "#FFC99D"))
            tool == Tool.NOTES -> Triple(paint("#FCF7E6", "#383321"), paint("#493E2B", "#FFEDC4"), paint("#72572D", "#F5DBA1"))
            tool == Tool.MEDIA -> Triple(paint("#1B4B41"), paint("#FFFFF6"), paint("#D0E9E0"))
            else -> Triple(white, ink, muted)
        }
        val box = FrameLayout(context)
        val layer = FrameLayout(context).apply {
            background = rounded(fill, 19)
            clipToOutline = true
        }
        box.addView(layer, BoxParams(MATCH, MATCH))
        val art = when (tool) {
            Tool.RSS -> R.drawable.lighthouse
            Tool.NOTES -> R.drawable.pencil
            Tool.MEDIA -> R.drawable.waveform
            else -> null
        }
        if (art != null && !missing && !narrow) {
            val w = when(tool) { Tool.RSS -> 67; Tool.NOTES -> 55; else -> 56 }
            val h = when(tool) { Tool.RSS -> 51; Tool.NOTES -> 44; else -> 24 }
            layer.addView(icon(art).apply { scaleType = ImageView.ScaleType.FIT_END },
                BoxParams(dp(w), dp(h), Gravity.BOTTOM or Gravity.END).apply {
                    if (tool != Tool.RSS) marginEnd = dp(10)
                    if (tool != Tool.RSS) bottomMargin = dp(12)
                })
        }
        val content = column()
        val pad = dp(if (narrow) 9 else 15)
        content.setPaddingRelative(pad, dp(14), pad, dp(14))
        val head = row()
        square(head, icon(tool.art(), if (tool == Tool.TODO && !missing) green else hint), if (narrow) 15 else 19, 5)
        flex(head, label(tool.brand, if (narrow) 12 else 14, hint, true))
        if (!narrow && tap != null) square(head, icon(R.drawable.ic_open, hint), 16)
        block(content, head)
        val name = label(card.title, if (narrow) 14 else 18, tone, true, 2)
        name.gravity = Gravity.CENTER_VERTICAL
        content.addView(name, LineParams(MATCH, 0, 1f))
        val actionText = when {
            missing && tap == null -> "不可用"
            missing -> "不可用 · 重试"
            tap == null -> "快捷卡"
            else -> "打开应用"
        }
        block(content, label(actionText, if (narrow) 11 else 12, hint))
        box.addView(content, BoxParams(MATCH, MATCH))
        box.minimumHeight = dp(if (narrow) 134 else 142)
        box.tag = "card-${tool.id}"
        box.contentDescription = "${card.title}，OmniFlow ${tool.brand}，$actionText"
        if (tap != null) {
            surface(box, Color.TRANSPARENT, 19)
            box.foreground = RippleDrawable(ColorStateList.valueOf(0x242A9170), null, rounded(Color.WHITE, 19))
            box.setOnClickListener { tap() }
        }
        return box
    }
}
