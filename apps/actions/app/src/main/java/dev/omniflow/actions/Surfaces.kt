package dev.omniflow.actions

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
internal const val NATURAL = ViewGroup.LayoutParams.WRAP_CONTENT

internal object Ink {
    val forest = Color.rgb(21, 63, 54)
    val green = Color.rgb(20, 91, 71)
    val black = Color.rgb(25, 46, 40)
    val muted = Color.rgb(83, 103, 94)
    val line = Color.rgb(218, 228, 218)
    val white = Color.WHITE
    val fog = Color.rgb(245, 247, 243)
    val mint = Color.rgb(232, 244, 233)
    val cream = Color.rgb(247, 242, 227)
    val warm = Color.rgb(255, 242, 219)
    val warning = Color.rgb(137, 63, 24)
    val disabled = Color.rgb(228, 234, 226)
}

internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun View.pad(horizontal: Int, vertical: Int = horizontal) {
    setPaddingRelative(context.dp(horizontal),context.dp(vertical),context.dp(horizontal),context.dp(vertical))
}

internal fun Context.shape(color: Int, radius: Int = 16, stroke: Int? = null) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

internal fun Context.interactive(color: Int, radius: Int = 12, line: Int? = null) =
    RippleDrawable(
        ColorStateList.valueOf(if (color == Ink.forest) 0x33ffffff else 0x22145B47),
        shape(color, radius, line), shape(Ink.white, radius)
    )

internal fun Context.line(vertical: Boolean = true, padding: Int = 0): LinearLayout =
    LinearLayout(this).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (!vertical) gravity = Gravity.CENTER_VERTICAL
        if (padding > 0) pad(padding)
    }

internal fun Context.card(inset: Int = 14) = line(padding = inset).apply {
    background = shape(Ink.white, 17, Ink.line)
}

internal fun <T : View> LinearLayout.put(
    view: T, width: Int = FILL, height: Int = NATURAL, weight: Float = 0f,
    top: Int = 0, left: Int = 0, right: Int = 0, bottom: Int = 0
): T {
    val params = LinearLayout.LayoutParams(width, height, weight)
    params.setMargins(0,context.dp(top),0,context.dp(bottom))
    params.marginStart = context.dp(left)
    params.marginEnd = context.dp(right)
    addView(view, params)
    return view
}

internal fun LinearLayout.grow(view: View, left: Int = 0, right: Int = 0) =
    put(view, width = 0, weight = 1f, left = left, right = right)

internal fun LinearLayout.rule() {
    put(View(context).apply { setBackgroundColor(Ink.line) }, height = context.dp(1))
}

internal fun Context.label(
    copy: CharSequence, size: Int = 15, color: Int = Ink.black,
    strong: Boolean = false, viewId: Int = View.NO_ID
): TextView = TextView(this).apply {
    id = viewId
    text = copy
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
    setTextColor(color)
    typeface = if (strong) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    includeFontPadding = false
    setLineSpacing(dp(2).toFloat(), 1f)
}

internal fun TextView.heading() {
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}

internal fun Context.picture(image: Int, tint: Int? = null) = ImageView(this).apply {
    setImageResource(image)
    if (tint != null) imageTintList = ColorStateList.valueOf(tint)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal enum class Tone { LINK, MAIN, SOFT, OUTLINE, DELETE }

internal fun Button.paint(tone: Tone) {
    val bg = when {
        !isEnabled && tone == Tone.LINK -> Color.TRANSPARENT
        !isEnabled -> Ink.disabled
        tone == Tone.MAIN -> Ink.forest
        tone == Tone.SOFT -> Ink.mint
        tone == Tone.OUTLINE -> Ink.white
        else -> Color.TRANSPARENT
    }
    val fg = when {
        !isEnabled -> Ink.muted
        tone == Tone.MAIN -> Ink.white
        tone == Tone.DELETE -> Ink.warning
        else -> Ink.green
    }
    background = context.interactive(bg, 12, Ink.line.takeIf { tone == Tone.OUTLINE })
    setTextColor(fg)
}

internal fun Context.action(
    title: CharSequence, viewId: Int = View.NO_ID, tone: Tone = Tone.LINK,
    enabled: Boolean = true, click: () -> Unit
): Button = Button(this).apply {
    id = viewId
    setAllCaps(false)
    text = title
    stateListAnimator = null
    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (tone == Tone.MAIN) 16f else 14f)
    typeface = Typeface.DEFAULT_BOLD
    minWidth = dp(48)
    minimumWidth = dp(48)
    minHeight = dp(48)
    minimumHeight = dp(48)
    isEnabled = enabled
    includeFontPadding = false
    gravity = Gravity.CENTER
    paint(tone)
    pad(if (tone == Tone.LINK) 7 else 10, 9)
    setOnClickListener { click() }
}

internal fun Context.iconButton(
    image: Int, label: CharSequence, viewId: Int = View.NO_ID,
    enabled: Boolean = true, click: () -> Unit
) = ImageButton(this).apply {
    id = viewId
    isEnabled = enabled
    contentDescription = label
    setImageResource(image)
    imageTintList = ColorStateList.valueOf(if (enabled) Ink.green else Color.rgb(154,169,159))
    background = interactive(Color.TRANSPARENT)
    pad(12)
    minimumWidth = dp(48)
    minimumHeight = dp(48)
    setOnClickListener { click() }
}

internal fun Context.field(description: String, hintText: String, multi: Boolean): EditText =
    EditText(this).apply {
        setTextColor(Ink.black)
        setHintTextColor(Ink.muted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.TOP or Gravity.START
        hint = hintText
        contentDescription = description
        isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= 26) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        imeOptions = (if (multi) EditorInfo.IME_FLAG_NO_EXTRACT_UI else EditorInfo.IME_ACTION_DONE) or
            (if (Build.VERSION.SDK_INT >= 26) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0)
        if (multi) {
            minLines = 3
            maxLines = 7
        } else {
            isSingleLine = true
            minimumHeight = dp(52)
        }
        isVerticalScrollBarEnabled = multi
        setLineSpacing(dp(2).toFloat(),1f)
        background = shape(Ink.fog, 12, Ink.line)
        pad(13, 12)
    }
