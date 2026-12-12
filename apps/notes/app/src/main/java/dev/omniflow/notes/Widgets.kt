package dev.omniflow.notes

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.textclassifier.TextClassifier
import android.widget.*
import kotlin.math.roundToInt

internal const val FILL = LayoutParams.MATCH_PARENT
internal const val WRAP = LayoutParams.WRAP_CONTENT
internal const val INK = 0xFF182F26.toInt()
internal const val PINE = 0xFF15543F.toInt()
internal const val GREEN = 0xFF195F48.toInt()
internal const val MUTED = 0xFF53695E.toInt()
internal const val MINT = 0xFFE3F1E8.toInt()
internal const val SAND = 0xFFF7F3E9.toInt()
internal const val PAPER = 0xFFF5F8F5.toInt()
internal const val BORDER = 0xFFDCE6DE.toInt()
internal const val ALERT = 0xFF9B3724.toInt()
internal const val BLUSH = 0xFFFFF1ED.toInt()
internal const val WHITE = Color.WHITE
internal const val CLEAR = Color.TRANSPARENT
internal enum class Tone { MAIN, LIGHT, PLAIN, REMOVE, TAG, CHOSEN }

internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun View.pad(x: Int, y: Int = 0, end: Int = x, bottom: Int = y) {
    setPaddingRelative(context.dp(x), context.dp(y), context.dp(end), context.dp(bottom))
}

internal fun Context.panel(fill: Int, radius: Int = 16, border: Int? = null, stroke: Int = 1) =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (border != null) setStroke(dp(stroke),border)
    }

internal fun Context.surface(fill: Int, radius: Int, border: Int? = null): Drawable {
    val base = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), panel(fill,radius,
            if (fill == GREEN) 0xFFA5D786.toInt() else GREEN, 2))
        addState(intArrayOf(),panel(fill,radius,border))
    }
    return RippleDrawable(ColorStateList.valueOf(if (fill == GREEN) 0x33FFFFFF else 0x17195F48),
        base, panel(WHITE,radius))
}

internal fun Context.column() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    isBaselineAligned = false
}
internal fun Context.row() = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    isBaselineAligned = false
}
internal fun <T: View> LinearLayout.put(view: T, width: Int = FILL, height: Int = WRAP,
                                       weight: Float = 0f, top: Int = 0, left: Int = 0): T {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(left)
    })
    return view
}
internal fun LinearLayout.gap(px: Int) {
    if (orientation == LinearLayout.VERTICAL) put(Space(context),FILL,context.dp(px))
    else put(Space(context),context.dp(px),1)
}
internal fun LinearLayout.rule() = put(View(context).apply { setBackgroundColor(BORDER) },FILL,context.dp(1))
internal fun Context.label(value: CharSequence, size: Int, color: Int = INK, bold: Boolean = false,
                           idTag: String? = null, lines: Int = 0) = TextView(this).apply {
    tag = idTag
    includeFontPadding = false
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium",Typeface.BOLD)
    setLineSpacing(0f,1.08f)
    if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    autoLinkMask = 0
    linksClickable = false
    if (Build.VERSION.SDK_INT >= 26) setTextClassifier(TextClassifier.NO_OP)
}
internal fun TextView.heading() {
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}
internal fun Context.picture(res: Int) = ImageView(this).apply {
    setImageResource(res)
    scaleType = ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}
internal fun Context.action(idTag: String, caption: String, tone: Tone = Tone.PLAIN,
                            icon: Int? = null, perform: () -> Unit): Button {
    val fill = when (tone) {
        Tone.MAIN, Tone.CHOSEN -> GREEN
        Tone.LIGHT -> MINT
        Tone.TAG -> PAPER
        Tone.PLAIN -> CLEAR
        Tone.REMOVE -> BLUSH
    }
    val fg = when (tone) {
        Tone.MAIN, Tone.CHOSEN -> WHITE
        Tone.REMOVE -> ALERT
        Tone.TAG -> MUTED
        else -> PINE
    }
    return Button(this,null,android.R.attr.borderlessButtonStyle).apply {
        tag = idTag
        includeFontPadding = false
        isAllCaps = false
        stateListAnimator = null
        minimumWidth = 0
        minWidth = 0
        minimumHeight = dp(48)
        minHeight = dp(48)
        letterSpacing = 0f
        setTextColor(fg)
        typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL)
        textSize = if (tone == Tone.TAG || tone == Tone.CHOSEN) 14f else 15f
        text = caption
        gravity = Gravity.CENTER
        isSelected = tone == Tone.CHOSEN
        background = surface(fill,if (tone == Tone.CHOSEN || tone == Tone.TAG) 24 else 15)
        pad(if (tone == Tone.PLAIN) 9 else 13,7)
        if (icon != null) {
            val art = getDrawable(icon)!!.mutate().apply { setTint(fg) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(art,null,null,null)
            compoundDrawablePadding = dp(6)
        }
        setOnClickListener { perform() }
    }
}

internal fun Context.field(idTag: String, name: String, placeholder: String, value: String,
                           size: Int, multiline: Boolean = false, updated: (String) -> Unit): EditText {
    return EditText(this).apply {
        tag = idTag
        includeFontPadding = false
        contentDescription = name
        hint = placeholder
        textSize = size.toFloat()
        setTextColor(INK)
        setHintTextColor(MUTED)
        background = null
        setSingleLine(!multiline)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        imeOptions = (if (multiline) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_NEXT) or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        if (Build.VERSION.SDK_INT >= 26) {
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextClassifier(TextClassifier.NO_OP)
        }
        gravity = Gravity.START or if (multiline) Gravity.TOP else Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        pad(1,5)
        autoLinkMask = 0
        linksClickable = false
        isSaveEnabled = false
        setText(value)
        setSelection(value.length)
        addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { updated(s?.toString().orEmpty()) }
        })
    }
}

internal fun Context.pane(child: View, name: String) = ScrollView(this).apply {
    tag = name
    isFillViewport = true
    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    isVerticalScrollBarEnabled = true
    addView(child, FrameLayout.LayoutParams(FILL,WRAP))
}

internal fun Context.strip(child: View) = HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled = false
    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    isFillViewport = true
    addView(child,FrameLayout.LayoutParams(WRAP,WRAP))
}
