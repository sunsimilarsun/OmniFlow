package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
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
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(22))
            background = OmniNativeUi.glassBackground(activity, p, 25, false)
        }
        sheet.addView(View(activity).apply {
            background = OmniNativeUi.background(activity, p.muted, 4)
        }, LinearLayout.LayoutParams(dp(42), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        })
        sheet.addView(TextView(activity).apply {
            text = heading
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(p.text)
            setPadding(dp(2), 0, dp(2), dp(8))
        })
        for (item in items) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(64)
                setPadding(dp(5), dp(8), dp(5), dp(8))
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
                setPadding(dp(9), dp(9), dp(9), dp(9))
                background = OmniNativeUi.background(activity, p.wash, 13, p.line)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                rightMargin = dp(12)
            })
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(TextView(activity).apply {
                text = item.label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.text)
            })
            body.addView(TextView(activity).apply {
                text = item.detail
                textSize = 11f
                setTextColor(p.secondary)
                maxLines = 2
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(body, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageView(activity).apply {
                setImageDrawable(OmniGlyph("forward", p.muted))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(17), dp(17)))
            sheet.addView(row)
        }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.34f)
        }
    }
}
