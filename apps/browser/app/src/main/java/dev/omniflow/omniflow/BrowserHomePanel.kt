package dev.omniflow.omniflow

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omniflow.browser.R

/** Native home content over the existing blank WebView; all navigation stays with its owner. */
// Created with callbacks by BrowserActivity, never inflated from XML.
@SuppressLint("ViewConstructor")
internal class BrowserHomePanel(
    private val activity: Activity,
    private val onOpen: (String) -> Unit,
    private val onSearch: () -> Unit,
    private val onBookmarks: () -> Unit,
    private val onSettings: () -> Unit,
) : ScrollView(activity) {
    data class Item(val title: String, val url: String)
    private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private var palette = OmniPalette.current(activity)
    private fun dp(value: Int) = OmniNativeUi.dp(context, value)

    init {
        isFillViewport = true
        isClickable = true
        content.setPadding(dp(20), dp(28), dp(20), dp(104))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun render(pinned: List<Item>, recent: List<Item>, showRecent: Boolean) {
        palette = OmniPalette.current(activity)
        setBackgroundColor(palette.screen)
        content.removeAllViews()
        content.addView(ImageView(context).apply {
            setImageDrawable(OmniGlyph("compass", palette.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        content.addView(label(R.string.browser_home_title, 24f, palette.text).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(6))
        })
        content.addView(label(R.string.browser_home_subtitle, 13f, palette.secondary).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(18))
        })
        content.addView(action(R.string.browser_home_search, onSearch).apply {
            gravity = Gravity.CENTER
            background = OmniNativeUi.background(context, palette.accentSoft, 17, palette.strongLine)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val shortcuts = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        shortcuts.addView(action(R.string.browser_home_bookmarks, onBookmarks),
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        shortcuts.addView(action(R.string.browser_home_settings, onSettings),
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        content.addView(shortcuts, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })
        section(R.string.browser_home_pinned)
        val pins = pinned.filter { BrowserUrlPolicy.isNetworkUrl(it.url) }.distinctBy { it.url }.take(12)
        if (pins.isEmpty()) {
            content.addView(action(R.string.browser_home_no_pinned, onBookmarks))
        } else {
            for (pair in pins.chunked(2)) {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEachIndexed { index, item ->
                    row.addView(site(item), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (index == 0) rightMargin = dp(8) })
                }
                if (pair.size == 1) row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                content.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = dp(8) })
            }
            if (pinned.size > 12) content.addView(action(R.string.browser_home_more_pinned, onBookmarks))
        }
        if (showRecent) {
            section(R.string.browser_home_recent)
            val visits = recent.filter { BrowserUrlPolicy.isNetworkUrl(it.url) }.distinctBy { it.url }.take(6)
            if (visits.isEmpty()) content.addView(label(R.string.browser_home_no_recent, 13f, palette.secondary)
                .apply { setPadding(dp(12), dp(12), dp(12), dp(12)) })
            else for (item in visits) content.addView(site(item),
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = dp(8) })
        }
    }

    private fun section(title: Int) {
        content.addView(label(title, 16f, palette.text).apply { setPadding(0, dp(22), 0, dp(10)) })
    }

    private fun site(item: Item) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = dp(80)
        setPadding(dp(13), dp(12), dp(13), dp(12))
        background = OmniNativeUi.background(context, palette.panel, 15, palette.line)
        isFocusable = true
        val title = item.title.ifBlank { Uri.parse(item.url).host ?: item.url }
        contentDescription = context.getString(R.string.browser_home_open_site, title)
        addView(OmniNativeUi.label(context, title, 14f, palette.text).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        addView(OmniNativeUi.label(context, Uri.parse(item.url).host.orEmpty(), 12f, palette.secondary).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(5), 0, 0)
        })
        setOnClickListener { onOpen(item.url) }
    }

    private fun label(id: Int, size: Float, color: Int): TextView =
        OmniNativeUi.label(context, context.getString(id), size, color)

    private fun action(id: Int, callback: () -> Unit): TextView = label(id, 14f, palette.accent).apply {
        minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10)); isFocusable = true
        setOnClickListener { callback() }
    }
}
