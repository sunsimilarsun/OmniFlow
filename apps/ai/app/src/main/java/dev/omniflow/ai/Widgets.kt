package dev.omniflow.ai

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal object Palette {
    val ink = Color.rgb(24, 44, 37)
    val forest = Color.rgb(17, 87, 68)
    val sage = Color.rgb(230, 241, 233)
    val paper = Color.rgb(247, 248, 244)
    val muted = Color.rgb(87, 106, 94)
    val edge = Color.rgb(217, 226, 218)
    val sand = Color.rgb(251, 244, 225)
    val amber = Color.rgb(112, 78, 28)
    val warning = Color.rgb(145, 53, 30)
    val redPaper = Color.rgb(252, 236, 228)
}

internal enum class Tone { MAIN, SOFT, LINE, QUIET, WARN }

/** Native controls, with logical start/end margins and system-scaled text. */
internal class Widgets(private val activity: Activity) {
    val widthDp get() = activity.resources.configuration.screenWidthDp
    val compact get() = widthDp < 365 || activity.resources.configuration.fontScale > 1.14f
    val gutter get() = when {
        widthDp >= 680 -> (widthDp - 640) / 2
        widthDp < 365 -> 16
        else -> 20
    }
    fun dp(v: Int) = (v * activity.resources.displayMetrics.density).roundToInt()
    fun row() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }
    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun round(fill: Int, radius: Int = 15, stroke: Int = 0) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (stroke != 0) setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    fun <V : View> put(
        parent: LinearLayout, child: V, top: Int = 0, space: Int = 0, weight: Float = 0f,
        height: Int = -2, width: Int = -3,
    ): V {
        val vertical = parent.orientation == LinearLayout.VERTICAL
        val w = when {
            weight > 0 && !vertical -> 0
            width > 0 -> dp(width)
            width != -3 -> width
            vertical -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val h = when {
            weight > 0 && vertical -> 0
            height > 0 -> dp(height)
            else -> height
        }
        parent.addView(child, LinearLayout.LayoutParams(w, h, weight).apply {
            topMargin = dp(top)
            marginStart = dp(space)
        })
        return child
    }

    /** A plain wrap-content View can consume the full AT_MOST height of a horizontal row. */
    fun spacer(parent: LinearLayout) {
        require(parent.orientation == LinearLayout.HORIZONTAL)
        put(parent, android.widget.Space(activity), weight = 1f, height = 0)
    }

    fun padded(view: View, x: Int, y: Int) = view.setPaddingRelative(dp(x), dp(y), dp(x), dp(y))
    fun card(fill: Int = Color.WHITE, padding: Int = 16): LinearLayout = column().apply {
        background = round(fill, 18, if (fill == Color.WHITE) Palette.edge else 0)
        padded(this, padding, padding)
    }
    fun label(text: String, size: Int = 15, color: Int = Palette.ink, bold: Boolean = false): TextView =
        TextView(activity).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(dp(if (size < 16) 2 else 3).toFloat(), 1f)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
    fun title(text: String, size: Int = 24) = label(text, size, Palette.ink, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }
    fun subtitle(text: String) = label(text, 14, Palette.muted)

    fun interactive(
        view: View, tag: String, fill: Int, border: Int = 0,
        radius: Int = 14, click: () -> Unit,
    ) {
        view.tag = tag
        view.isFocusable = true
        view.isClickable = true
        view.minimumHeight = dp(48)
        val colors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0x55d99c3d, 0x22115744),
        )
        view.background = RippleDrawable(colors, round(fill, radius, border), round(Color.WHITE, radius))
        view.setOnClickListener { click() }
    }

    fun button(tag: String, text: String, tone: Tone = Tone.LINE, action: () -> Unit): Button =
        Button(activity).apply {
            val (ink, fill) = when (tone) {
                Tone.MAIN -> Color.WHITE to Palette.forest
                Tone.SOFT -> Palette.forest to Palette.sage
                Tone.LINE -> Palette.forest to Color.WHITE
                Tone.QUIET -> Palette.forest to Color.TRANSPARENT
                Tone.WARN -> Palette.warning to Palette.redPaper
            }
            stateListAnimator = null
            isAllCaps = false
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (tone == Tone.QUIET) 14f else 15f)
            gravity = Gravity.CENTER
            this.text = text
            interactive(this, tag, fill, if (tone == Tone.LINE) Palette.edge else 0, 14, action)
            padded(this, if (tone == Tone.QUIET) 7 else if (compact) 9 else 13, 10)
        }

    fun field(
        tag: String, text: String, placeholder: String, lines: Int = 1,
        onChange: (String) -> Unit,
    ): EditText = FlowEdit(activity).apply {
        this.tag = tag
        isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= 26) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(Palette.ink)
        setHintTextColor(Palette.muted)
        hint = placeholder
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        setSingleLine(lines == 1)
        setHorizontallyScrolling(lines == 1)
        minLines = lines
        maxLines = if (lines == 1) 1 else 12
        gravity = Gravity.START or if (lines > 1) Gravity.TOP else Gravity.CENTER_VERTICAL
        minHeight = dp(52)
        setLineSpacing(dp(3).toFloat(), 1f)
        background = round(Color.WHITE, 13, Palette.edge)
        padded(this, 14, 12)
        setText(text)
        onFocusChangeListener = View.OnFocusChangeListener { view, focused ->
            view.background = round(Color.WHITE, 13, if (focused) Palette.forest else Palette.edge)
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onChange(s?.toString().orEmpty())
        })
    }

    fun form(
        parent: LinearLayout, name: String, tag: String, value: String, hint: String,
        lines: Int = 1, top: Int = 16, changed: (String) -> Unit,
    ): EditText {
        val caption = put(parent, label(name, 14, Palette.ink, true), top)
        val input = put(parent, field(tag, value, hint, lines, changed), 7)
        input.id = View.generateViewId()
        caption.labelFor = input.id
        return input
    }

    fun message(parent: LinearLayout, text: String, warning: Boolean = false): TextView {
        val msg = label(text, 14, if (warning) Palette.warning else Palette.amber)
        msg.background = round(if (warning) Palette.redPaper else Palette.sand)
        padded(msg, 14, 12)
        return put(parent, msg, 14)
    }
}

/** Let a tall text box scroll internally until an edge is reached, then scroll the parent. */
private class FlowEdit(context: Context) : EditText(context) {
    private var lastY = 0f
    // Observe nested scrolling only. EditText owns selection, tap and accessibility actions.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(
                canScrollVertically(-1) || canScrollVertically(1),
            )
            MotionEvent.ACTION_MOVE -> parent?.requestDisallowInterceptTouchEvent(
                canScrollVertically(if (event.y < lastY) 1 else -1),
            )
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        lastY = event.y
        return super.dispatchTouchEvent(event)
    }
}
