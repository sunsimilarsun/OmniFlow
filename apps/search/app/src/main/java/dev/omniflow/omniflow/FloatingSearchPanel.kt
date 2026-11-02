package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Product UI 1.0. The OS owns the wallpaper and keyboard; this view never draws either. */
internal class FloatingSearchPanel(
    context: Context,
    private val onDismiss: () -> Unit,
    private val onSourcePicker: () -> Unit,
    private val onConfigure: () -> Unit,
    private val onAi: () -> Unit,
) : FrameLayout(context) {
    private fun dp(value: Int) = SearchProductUi.dp(context, value)
    private var palette = OmniPalette.current(context)
    private var product = SearchProductPreferences()
    private var backgroundBlur = false
    private var labels = true
    private var onMenu = onConfigure
    private var onPermissions = onConfigure
    private var scope = SearchResultScope.ALL
    private var onScopeChanged: (String) -> Unit = {}
    private var selectedIcon: Drawable? = null
    private val body = SearchProductUi.column(context)
    private val top = SearchProductUi.column(context)
    private val surface = LinearLayout(context)
    private val helperRow = LinearLayout(context)
    private val helperText = SearchProductUi.label(context, "本机优先 · 按需联网", 10f, palette, true)
    private val scopeSettings = SearchProductUi.label(context, "范围与权限  ›", 10f, palette, true)
    private val scopeItems = LinearLayout(context)
    private val scopeScroll = HorizontalScrollView(context)
    private val dock = LinearLayout(context)
    val input = EditText(context)
    val sources = LinearLayout(context)
    val results = SearchProductUi.column(context)
    val resultScroll = FloatingResultScroll(context, onDismiss)
    private val hints = mutableListOf<TextView>()
    private val current = OmniNativeUi.iconButton(context, "search", "使用默认搜索方式立即搜索", palette, onSourcePicker)
    private val clear = OmniNativeUi.iconButton(context, "close", "清空搜索词", palette) { input.text.clear(); input.requestFocus() }
    private val ai = OmniNativeUi.iconButton(context, "sparkle", "交给已配置的 AI", palette, onAi)
    private val menu = OmniNativeUi.iconButton(context, "more", "搜索菜单", palette) { onMenu() }
    private var noticeView: TextView? = null
    private val hideNotice = Runnable { noticeView?.let { removeView(it) }; noticeView = null }
    val selectedIconView: ImageView get() = current

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { onDismiss() }
        isFocusable = true; isFocusableInTouchMode = true
        body.setBackgroundColor(Color.TRANSPARENT)
        addView(body, LayoutParams(-1, -1))
        top.setPadding(dp(13), dp(10), dp(13), 0)
        surface.gravity = Gravity.CENTER_VERTICAL
        surface.setPadding(dp(5), dp(6), dp(5), dp(6))
        surface.isClickable = true
        surface.addView(current, LinearLayout.LayoutParams(dp(48), dp(48)))
        input.apply {
            hint = "应用、联系人、快捷入口…"
            contentDescription = "搜索内容"
            setSingleLine(true); background = null
            setPadding(dp(2), 0, dp(2), 0)
            filters = arrayOf(InputFilter.LengthFilter(SearchProductPolicy.MAX_SEARCH_TEXT))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        surface.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f))
        clear.visibility = View.GONE
        surface.addView(clear, LinearLayout.LayoutParams(dp(48), dp(48)))
        ai.visibility = View.GONE
        surface.addView(ai, LinearLayout.LayoutParams(dp(48), dp(48)))
        surface.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)))
        top.addView(surface, LinearLayout.LayoutParams(-1, -2))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        })
        helperRow.gravity = Gravity.CENTER_VERTICAL
        helperRow.setPadding(dp(4), 0, 0, 0)
        helperRow.addView(helperText, LinearLayout.LayoutParams(0, dp(48), 1f))
        helperText.gravity = Gravity.CENTER_VERTICAL
        scopeSettings.apply {
            gravity = Gravity.CENTER; isFocusable = true; minimumWidth = dp(96)
            setOnClickListener { onPermissions() }
        }
        helperRow.addView(scopeSettings, LinearLayout.LayoutParams(-2, dp(48)))
        top.addView(helperRow)
        scopeScroll.isHorizontalScrollBarEnabled = false
        scopeScroll.addView(scopeItems, ViewGroup.LayoutParams(-2, -2))
        top.addView(scopeScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        body.addView(top, LinearLayout.LayoutParams(-1, -2))
        results.setPadding(dp(13), 0, dp(13), dp(6))
        resultScroll.apply { isVerticalScrollBarEnabled = false; isFillViewport = false; clipToPadding = false }
        resultScroll.addView(results, ViewGroup.LayoutParams(-1, -2))
        body.addView(resultScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        sources.gravity = Gravity.CENTER_VERTICAL
        sources.setPadding(dp(6), 0, dp(6), 0)
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(sources, ViewGroup.LayoutParams(-2, -1))
        }
        dock.gravity = Gravity.CENTER_VERTICAL
        dock.setPadding(0, dp(7), 0, dp(7))
        dock.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        body.addView(dock, LinearLayout.LayoutParams(-1, dp(75)).apply { setMargins(dp(13), dp(7), dp(13), dp(8)) })
        repaint()
    }

    fun setMenuAction(action: () -> Unit) { onMenu = action }
    fun setPermissionsAction(action: () -> Unit) { onPermissions = action }
    fun setAiVisible(visible: Boolean) { ai.visibility = if (visible) View.VISIBLE else View.GONE }
    fun setSelectedIconDrawable(icon: Drawable) { selectedIcon = icon; current.setImageDrawable(icon) }
    fun setPalette(value: OmniPalette) { palette = value; repaint() }
    fun setProductPreferences(value: SearchProductPreferences) { product = value; repaint(); resizeDock() }
    fun setBackgroundBlurEnabled(value: Boolean) { if (backgroundBlur != value) { backgroundBlur = value; repaint() } }
    fun setSourceLabelVisibility(value: Boolean) { labels = value; resizeDock() }
    private fun resizeDock() {
        (dock.layoutParams as? LinearLayout.LayoutParams)?.let {
            it.height = dp(SearchProductPolicy.dockHeight(labels, product.textPercent)); dock.layoutParams = it
        }
    }
    fun setResultScope(value: String, handler: (String) -> Unit) {
        scope = value.takeIf(SearchResultScope::valid) ?: SearchResultScope.ALL
        onScopeChanged = handler; renderScopes()
    }
    private fun renderScopes() {
        scopeItems.removeAllViews()
        SearchResultScope.choices.forEach { (key, title) ->
            scopeItems.addView(SearchProductUi.button(context, title, palette, key == scope) {
                if (scope != key) { scope = key; renderScopes(); onScopeChanged(key) }
            }.apply {
                textSize = 11f * product.textScale
                contentDescription = "本机结果筛选：$title"
            }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(6) })
        }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        helperRow.visibility = if (h in 1 until dp(390)) View.GONE else View.VISIBLE
        // Vertical measurement, not fixed top margins, keeps scaled text clear of the IME.
    }
    private fun repaint() {
        surface.background = SearchProductUi.glass(context, palette, 21, product, backgroundBlur)
        dock.background = SearchProductUi.glass(context, palette, 21, product, backgroundBlur)
        input.textSize = 14f * product.textScale
        input.setTextColor(SearchProductUi.ink(palette)); input.setHintTextColor(SearchProductUi.sub(palette))
        helperText.setTextColor(SearchProductUi.sub(palette)); scopeSettings.setTextColor(SearchProductUi.sub(palette))
        helperText.textSize = 10f * product.textScale; scopeSettings.textSize = 10f * product.textScale
        current.setImageDrawable(selectedIcon ?: OmniGlyph("search", palette.accent))
        menu.setImageDrawable(OmniGlyph("more", SearchProductUi.sub(palette)))
        clear.setImageDrawable(OmniGlyph("close", SearchProductUi.sub(palette)))
        renderScopes()
        for (i in 0 until results.childCount) results.getChildAt(i).let {
            if (it.tag == "glass_result") it.background = SearchProductUi.glass(context, palette, 17, product, backgroundBlur)
        }
        hints.forEach { it.setTextColor(SearchProductUi.sub(palette)) }
    }
    fun selected(name: String, glyph: String, appIcon: Drawable? = null) {
        current.contentDescription = "默认搜索方式 $name，点击立即搜索"
        selectedIcon = appIcon ?: SearchProductUi.glyph(glyph, palette.accent); current.setImageDrawable(selectedIcon)
        // Default name remains in accessibility, never in the visible input.
    }
    fun sourceTile(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
        showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure): View =
        sourceTileWithIcon(name, glyph, selected, appIcon, showLabel, onTap, onLongPress)
    fun sourceTileWithIcon(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
        showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure,
        bindIcon: ((ImageView) -> Unit)? = null): View {
        val tile = SearchProductUi.column(context).apply {
            gravity = Gravity.CENTER; isSelected = false; isFocusable = true
            contentDescription = "立即使用 $name 搜索"; minimumHeight = dp(48)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            setOnClickListener { onTap() }; setOnLongClickListener { onLongPress(); true }
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(appIcon ?: SearchProductUi.glyph(glyph, palette.accent))
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(29), dp(29))); bindIcon?.invoke(icon)
        if (showLabel) tile.addView(SearchProductUi.label(context, name, 10f * product.textScale, palette, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        tile.layoutParams = LinearLayout.LayoutParams(dp(59), -1).apply { marginEnd = dp(2) }
        return tile
    }
    /** Product v1.0 explicitly includes an administrative + tile. It never submits a query. */
    fun finishSources(diagnostics: () -> Unit) {
        val manage = sourceTileWithIcon("管理", "plus", false, showLabel = labels, onTap = onConfigure)
        manage.contentDescription = "管理搜索来源与快捷入口"
        sources.addView(manage)
        menu.setOnLongClickListener { diagnostics(); true }
    }
    fun glassSurfaces(): List<View> = listOf(surface, dock) +
        (0 until scopeItems.childCount).map(scopeItems::getChildAt) +
        (0 until results.childCount).map(results::getChildAt).filter { it.tag == "glass_result" }
    fun card(title: String, subtitle: String, kind: String, click: () -> Unit) =
        cardWithIcon(title, subtitle, kind, null, click)
    fun cardWithIcon(title: String, subtitle: String, kind: String,
        bindIcon: ((ImageView) -> Unit)? = null, click: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(SearchProductPolicy.RESULT_MIN_DP)
            setPadding(dp(11), dp(10), dp(11), dp(10)); tag = "glass_result"
            background = SearchProductUi.glass(context, palette, 17, product, backgroundBlur)
            isFocusable = true; setOnClickListener { click() }; contentDescription = "$title，$subtitle"
        }
        val icon = ImageView(context).apply {
            setImageDrawable(OmniGlyph(kind, palette.accent)); scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(dp(5), dp(5), dp(5), dp(5)); background = OmniNativeUi.background(context, palette.wash, 13)
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(39), dp(39))); bindIcon?.invoke(icon)
        row.addView(SearchProductUi.column(context).apply {
            setPadding(dp(10), 0, dp(8), 0)
            addView(SearchProductUi.label(context, title, 13f * product.textScale, palette).apply { setTypeface(null, Typeface.BOLD); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(SearchProductUi.label(context, subtitle, 11f * product.textScale, palette, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(context).apply { setImageDrawable(SearchProductUi.glyph(if (kind == "calculator") "copy" else "forward", palette.muted)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(15), dp(15)))
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SearchProductPolicy.RESULT_GAP_DP) }
        return row
    }
    fun resultHeading(title: String, subtitle: String = "") {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(3), dp(8), dp(3), dp(9)) }
        row.addView(SearchProductUi.label(context, title, 11f * product.textScale, palette, true), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(SearchProductUi.label(context, subtitle, 10f * product.textScale, palette, true))
        results.addView(row)
    }
    fun clearResults() { results.removeAllViews(); hints.clear(); resultScroll.visibility = View.VISIBLE }
    fun message(text: String) {
        val label = SearchProductUi.label(context, text, 12f * product.textScale, palette, true).apply { setPadding(dp(12), dp(12), dp(12), dp(12)) }
        hints.add(label); results.addView(label)
    }
    fun notice(text: String) {
        removeCallbacks(hideNotice); hideNotice.run()
        val label = TextView(context).apply {
            this.text = text; textSize = 12f; setTextColor(Color.WHITE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.background(context, SearchProductUi.primary(palette), 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            isClickable = true; setOnClickListener { hideNotice.run() }
        }
        noticeView = label
        addView(label, LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(18), 0, dp(18), dp(SearchProductPolicy.dockHeight(labels, product.textPercent) + 22))
        })
        postDelayed(hideNotice, 6000L)
    }
    override fun onDetachedFromWindow() { removeCallbacks(hideNotice); hideNotice.run(); super.onDetachedFromWindow() }
}
