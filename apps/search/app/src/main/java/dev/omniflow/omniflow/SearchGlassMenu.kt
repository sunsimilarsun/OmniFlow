package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A small native bottom menu with Demo-like glass cards. It does not change
 * the parent Activity's window theme or request cross-window background blur.
 * All actions remain explicit user taps, including diagnostics and settings.
 */
internal object SearchGlassMenu {
    internal data class Item(
        val label: String,
        val detail: String,
        val glyph: String,
        val onSelect: () -> Unit
    )

    fun show(activity: Activity, heading: String, items: List<Item>) {
        if (activity.isFinishing || activity.isDestroyed || items.isEmpty()) return
        val p = OmniPalette.current(activity, OmniUiPreferences.peek().theme)
        fun dp(value: Int) = OmniNativeUi.dp(activity, value)
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val availableWidth = activity.window.decorView.width.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.widthPixels
        val availableHeight = activity.window.decorView.height.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.heightPixels
        val heightLimit = ((availableHeight * .85f).toInt() - dp(32)).coerceAtLeast(1)
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val parentLimit = View.MeasureSpec.getSize(heightMeasureSpec)
                val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) ==
                    View.MeasureSpec.UNSPECIFIED) heightLimit else minOf(heightLimit, parentLimit)
                super.onMeasure(widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            clipToPadding = false
        }
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = OmniNativeUi.glassBackground(activity, p, 26, false)
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, dp(6))
        }
        header.addView(TextView(activity).apply {
            text = heading
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(p.text)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(OmniNativeUi.iconButton(activity, "close", "关闭菜单", p) {
            dialog.dismiss()
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        sheet.addView(header)
        for (item in items) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(72)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = OmniNativeUi.touchFeedback(activity, p, 16)
                isClickable = true
                isFocusable = true
                contentDescription = item.label + "，" + item.detail
                setOnClickListener {
                    dialog.dismiss()
                    item.onSelect()
                }
            }
            row.addView(ImageView(activity).apply {
                setImageDrawable(OmniGlyph(item.glyph, p.accent))
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = OmniNativeUi.background(activity, p.accentSoft, 14)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                rightMargin = dp(12)
            })
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            body.addView(TextView(activity).apply {
                text = item.label
                textSize = 16f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(p.text)
            })
            body.addView(TextView(activity).apply {
                text = item.detail
                textSize = 12f
                setTextColor(p.secondary)
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(body, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageView(activity).apply {
                setImageDrawable(OmniGlyph("forward", p.muted))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                leftMargin = dp(8)
            })
            sheet.addView(row)
        }
        scroll.addView(sheet)
        val frame = FrameLayout(activity).apply {
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(scroll, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(frame)
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(minOf(availableWidth, dp(600)),
                WindowManager.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.22f)
        }
    }
}
