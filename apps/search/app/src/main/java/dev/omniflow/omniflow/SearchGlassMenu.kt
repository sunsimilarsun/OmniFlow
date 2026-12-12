package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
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

    fun show(activity: Activity, heading: String, items: List<Item>): Dialog? {
        if (activity.isFinishing || activity.isDestroyed || items.isEmpty()) return null
        val p = OmniPalette.current(activity, OmniUiPreferences.peek().theme)
        fun dp(value: Int) = OmniNativeUi.dp(activity, value)
        val dialog = Dialog(activity)
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(OmniSpacing.LG), dp(OmniSpacing.SM + 2), dp(OmniSpacing.LG), dp(OmniSpacing.XL - 2))
            background = OmniNativeUi.glassBackground(activity, p, OmniSpacing.RADIUS_LG + 4, false)
        }
        sheet.addView(View(activity).apply {
            background = OmniNativeUi.background(activity, p.textMuted, OmniSpacing.XS - 2)
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(OmniSpacing.MD + 2)
        })
        sheet.addView(TextView(activity).apply {
            text = heading
            textSize = OmniTypography.title.size
            typeface = OmniTypography.title.typeface
            setTextColor(p.text)
            setPadding(dp(2), 0, dp(2), dp(OmniSpacing.SM))
        })
        for (item in items) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(OmniSpacing.XS + 1), dp(OmniSpacing.SM), dp(OmniSpacing.XS + 1), dp(OmniSpacing.SM))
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
                setPadding(dp(OmniSpacing.SM), dp(OmniSpacing.SM), dp(OmniSpacing.SM), dp(OmniSpacing.SM))
                background = OmniNativeUi.background(activity, p.wash, OmniSpacing.RADIUS_SM + 2, p.border)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                rightMargin = dp(OmniSpacing.MD)
            })
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(TextView(activity).apply {
                text = item.label
                textSize = OmniTypography.headline.size
                typeface = OmniTypography.headline.typeface
                setTextColor(p.text)
            })
            body.addView(TextView(activity).apply {
                text = item.detail
                textSize = OmniTypography.caption.size
                typeface = OmniTypography.caption.typeface
                setTextColor(p.textSecondary)
                maxLines = 2
                setPadding(0, dp(OmniSpacing.XS - 1), 0, 0)
            })
            row.addView(body, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageView(activity).apply {
                setImageDrawable(OmniGlyph("forward", p.textMuted))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(17), dp(17)))
            sheet.addView(row)
        }
        // A short screen or visible IME must not make the last menu actions unreachable.
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val visible = Rect()
                activity.window.decorView.getWindowVisibleDisplayFrame(visible)
                val available = visible.height().takeIf { it > 0 }
                    ?: resources.displayMetrics.heightPixels
                val limit = (available - dp(24)).coerceAtLeast(1)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val bounded = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
                    limit else minOf(limit, size)
                super.onMeasure(widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(bounded, MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(sheet)
        }
        dialog.setContentView(scroll)
        try {
            dialog.show()
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(.28f)
            }
        } catch (error: RuntimeException) {
            // A partially shown OEM window must not remain behind the platform fallback.
            runCatching { dialog.dismiss() }
            throw error
        }
        return dialog
    }
}
