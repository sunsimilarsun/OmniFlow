package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Product UI 1.0: transparent host; native input, local filters and independent glass surfaces.
 * No simulated wallpaper/keyboard/favorites, no network and no execution decisions in this view.
 */
internal class FloatingSearchPanel(
    context: Context,
    private val onDismiss: () -> Unit,
    private val onSourcePicker: () -> Unit,
    private val onConfigure: () -> Unit,
    private val onAi: () -> Unit
) : FrameLayout(context) {
    private fun dp(n: Int) = OmniNativeUi.dp(context, n)
    private var palette = OmniPalette.current(context)
    private var options = SearchDisplayOptions()
    private var style = SearchProductStyle(context, palette.dark, options)
    private var backgroundBlur = false
    private var showSourceLabels = true
    private var activeResultScope = SearchResultScope.ALL
    private var onScopeChanged: (String) -> Unit = {}
    private var onMenu: () -> Unit = onConfigure
    private var onPermissions: () -> Unit = onConfigure
    private var selectedIcon: Drawable? = null
    private var noticeView: TextView? = null
    private val hints = mutableListOf<TextView>()
    private val column = LinearLayout(context)
    private val header = LinearLayout(context)
    private val surface = LinearLayout(context)
    val input = EditText(context)
    val sources = LinearLayout(context)
    val results = LinearLayout(context)
    val resultScroll = FloatingResultScroll(context, onDismiss)
    private val current: ImageButton = OmniNativeUi.iconButton(context, "search", "使用默认来源搜索", palette, onSourcePicker)
    private val clear = OmniNativeUi.iconButton(context, "close", "清空输入", palette) {
        input.text.clear(); input.requestFocus()
    }
    private val ai = OmniNativeUi.iconButton(context, "sparkle", "交给已配置的 AI", palette, onAi)
    private val menu = OmniNativeUi.iconButton(context, "more", "搜索菜单", palette) { onMenu() }
    private val helper = LinearLayout(context)
    private val helperText = TextView(context)
    private val permissions = TextView(context)
    private val scopeScroll = HorizontalScrollView(context)
    private val scopeItems = LinearLayout(context)
    private val dock = LinearLayout(context)
    private val sourceScroll = HorizontalScrollView(context)
    private val manage = LinearLayout(context)
    private val manageIcon = ImageView(context)
    private val manageLabel = TextView(context)
    val selectedIconView: ImageView get() = current

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { onDismiss() }
        column.orientation = LinearLayout.VERTICAL
        addView(column, LayoutParams(-1, -1))
        header.orientation = LinearLayout.VERTICAL
        header.setPadding(dp(13), dp(10), dp(13), 0)
        column.addView(header, LinearLayout.LayoutParams(-1, -2))
        surface.orientation = LinearLayout.HORIZONTAL
        surface.gravity = Gravity.CENTER_VERTICAL
        surface.minimumHeight = dp(60)
        surface.setPadding(dp(4), dp(5), dp(4), dp(5))
        surface.isClickable = true
        surface.addView(current, LinearLayout.LayoutParams(dp(48), dp(48)))
        input.apply {
            hint = "应用、联系人、快捷入口…"; contentDescription = "搜索内容"
            setSingleLine(true); background = null; textSize = 14f
            setPadding(dp(2), 0, dp(2), 0); minimumHeight = dp(48)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(android.text.InputFilter.LengthFilter(8192))
        }
        surface.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        clear.visibility = View.GONE
        surface.addView(clear, LinearLayout.LayoutParams(dp(48), dp(48)))
        ai.visibility = View.GONE
        surface.addView(ai, LinearLayout.LayoutParams(dp(48), dp(48)))
        surface.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(surface, LinearLayout.LayoutParams(-1, -2))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        helper.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), 0, 0, 0)
        }
        helperText.text = "本机优先 · 按需联网"
        helper.addView(helperText, LinearLayout.LayoutParams(0, -2, 1f))
        permissions.apply {
            text = "范围与权限  ›"; minimumHeight = dp(48); gravity = Gravity.CENTER
            setPadding(dp(6), 0, 0, 0); isClickable = true; isFocusable = true
            contentDescription = "范围与权限"
            setOnClickListener { onPermissions() }
        }
        helper.addView(permissions, LinearLayout.LayoutParams(-2, -2))
        header.addView(helper, LinearLayout.LayoutParams(-1, -2))
        scopeItems.orientation = LinearLayout.HORIZONTAL
        scopeScroll.apply { isHorizontalScrollBarEnabled = false; isFillViewport = false }
        scopeScroll.addView(scopeItems, ViewGroup.LayoutParams(-2, -2))
        header.addView(scopeScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        results.orientation = LinearLayout.VERTICAL
        results.setPadding(dp(13), 0, dp(13), dp(6))
        resultScroll.apply { isVerticalScrollBarEnabled = false; isFillViewport = false; clipToPadding = false }
        resultScroll.addView(results)
        column.addView(resultScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        sources.apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sourceScroll.apply { isHorizontalScrollBarEnabled = false; isFillViewport = false }
        sourceScroll.addView(sources, ViewGroup.LayoutParams(-2, -2))
        dock.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(7), dp(6), dp(7)); isClickable = true
        }
        dock.addView(sourceScroll, LinearLayout.LayoutParams(0, -2, 1f))
        manage.apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            minimumWidth = dp(48); minimumHeight = dp(48)
            setPadding(dp(3), dp(5), dp(3), dp(5))
            contentDescription = "管理搜索来源与快捷入口"; isClickable = true; isFocusable = true
            setOnClickListener { onConfigure() }
        }
        manageIcon.setImageDrawable(SearchProductGlyph("plus", style.sub))
        manage.addView(manageIcon, LinearLayout.LayoutParams(dp(22), dp(22)))
        manageLabel.text = "管理"; manageLabel.gravity = Gravity.CENTER
        manage.addView(manageLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        // Latest demo has a management affordance. It is NOT a source and never gains selection.
        dock.addView(manage, LinearLayout.LayoutParams(dp(48), -2))
        column.addView(dock, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(13), dp(7), dp(13), dp(8))
        })
        repaint()
    }
    fun setMenuAction(action: () -> Unit) { onMenu = action }
    fun setPermissionsAction(action: () -> Unit) { onPermissions = action }
    fun setAiVisible(visible: Boolean) { ai.visibility = if (visible) View.VISIBLE else View.GONE }
    fun setSelectedIconDrawable(icon: Drawable) { selectedIcon = icon; current.setImageDrawable(icon) }
    fun setPalette(value: OmniPalette) { palette = value; repaint() }
    fun setDisplayOptions(value: SearchDisplayOptions) { options = value; repaint() }
    fun setResultScope(scope: String, handler: (String) -> Unit) {
        activeResultScope = scope.takeIf(SearchResultScope::valid) ?: SearchResultScope.ALL
        onScopeChanged = handler; renderResultScopeChips()
    }
    private fun renderResultScopeChips() {
        val previousX = scopeScroll.scrollX
        scopeItems.removeAllViews()
        for ((key, name) in SearchResultScope.choices) {
            val chip = style.chip(name, key == activeResultScope) {
                if (activeResultScope != key) {
                    activeResultScope = key; renderResultScopeChips(); onScopeChanged(key)
                }
            }
            chip.contentDescription = "本机结果筛选：$name"
            scopeItems.addView(chip)
        }
        scopeScroll.post { scopeScroll.scrollTo(previousX, 0) }
    }
    fun setBackgroundBlurEnabled(enabled: Boolean) {
        if (backgroundBlur == enabled) return
        backgroundBlur = enabled; repaint()
    }
    fun setSourceLabelVisibility(visible: Boolean) {
        showSourceLabels = visible
        manageLabel.visibility = if (visible) View.VISIBLE else View.GONE
        dock.minimumHeight = dp(if (visible) 75 else 57)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        helper.visibility = if (h in 1 until dp(360)) View.GONE else View.VISIBLE
    }
    private fun repaint() {
        style = SearchProductStyle(context, palette.dark, options)
        surface.background = style.glass(21, backgroundBlur)
        dock.background = style.glass(21, backgroundBlur)
        input.setTextColor(style.ink); input.setHintTextColor(style.quiet); input.textSize = style.sp(14f)
        helperText.setTextColor(style.sub); helperText.textSize = style.sp(10f)
        permissions.setTextColor(style.sub); permissions.textSize = style.sp(10f)
        manageLabel.setTextColor(style.sub); manageLabel.textSize = style.sp(10f)
        manageIcon.setImageDrawable(SearchProductGlyph("plus", style.sub))
        clear.setImageDrawable(OmniGlyph("close", style.sub))
        menu.setImageDrawable(OmniGlyph("more", style.sub))
        ai.setImageDrawable(OmniGlyph("sparkle", style.sub))
        current.setImageDrawable(selectedIcon ?: OmniGlyph("search", style.accent))
        renderResultScopeChips(); setSourceLabelVisibility(showSourceLabels)
        for (i in 0 until results.childCount) {
            results.getChildAt(i).takeIf { it.tag == "glass_result" }?.background = style.glass(17, backgroundBlur)
        }
        hints.forEach { it.setTextColor(style.sub) }
    }
    /** Only painted regions; neither the helper text nor the full-screen container is blurred. */
    fun glassSurfaces(): List<View> = listOf<View>(surface, dock) +
        (0 until scopeItems.childCount).map(scopeItems::getChildAt) +
        (0 until results.childCount).map(results::getChildAt).filter { it.tag == "glass_result" }
    fun selected(name: String, glyph: String, appIcon: Drawable? = null) {
        current.contentDescription = "默认搜索方式 $name，点击立即搜索"
        selectedIcon = appIcon ?: OmniGlyph(glyph, style.accent)
        current.setImageDrawable(selectedIcon)
    }
    fun sourceTile(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
                   showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure): View =
        sourceTileWithIcon(name, glyph, selected, appIcon, showLabel, onTap, onLongPress, null)
    @Suppress("UNUSED_PARAMETER")
    fun sourceTileWithIcon(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
                          showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure,
                          bindIcon: ((ImageView) -> Unit)? = null): View {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            minimumHeight = dp(if (showLabel) 61 else 48); minimumWidth = dp(54)
            setPadding(dp(3), dp(3), dp(3), dp(3)); isSelected = false
            isClickable = true; isFocusable = true; contentDescription = "立即使用 $name 搜索"
            setOnClickListener { onTap() }; setOnLongClickListener { onLongPress(); true }
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(appIcon ?: OmniGlyph(glyph, style.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(29), dp(29))); bindIcon?.invoke(icon)
        if (showLabel) tile.addView(style.label(name, 10f, style.sub).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        tile.layoutParams = LinearLayout.LayoutParams(dp(58), -2).apply { rightMargin = dp(2) }
        return tile
    }
    fun finishSources(diagnostics: () -> Unit) { menu.setOnLongClickListener { diagnostics(); true } }
    fun card(title: String, subtitle: String, kind: String, click: () -> Unit): View =
        cardWithIcon(title, subtitle, kind, null, click)
    fun cardWithIcon(title: String, subtitle: String, kind: String,
                     bindIcon: ((ImageView) -> Unit)? = null, click: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68); setPadding(dp(11), dp(10), dp(11), dp(10))
            tag = "glass_result"; background = style.glass(17, backgroundBlur)
            isClickable = true; isFocusable = true; contentDescription = "$title，$subtitle"
            setOnClickListener { click() }
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(OmniGlyph(kind, style.accent)); setPadding(dp(6), dp(6), dp(6), dp(6))
            background = OmniNativeUi.background(context, style.wash, 12)
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(39), dp(39))); bindIcon?.invoke(icon)
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(6), 0) }
        copy.addView(style.label(title, 13f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        copy.addView(style.label(subtitle, 11f, style.sub).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
        })
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(context).apply { setImageDrawable(SearchProductGlyph(if (kind == "calculator") "copy" else "forward", style.quiet)) },
            LinearLayout.LayoutParams(dp(15), dp(15)))
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return row
    }
    fun resultHeading(title: String, subtitle: String) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(8), dp(3), dp(9))
        }
        row.addView(style.label(title, 11f, style.sub), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(style.label(subtitle, 10f, style.quiet))
        results.addView(row)
    }
    fun clearResults() { results.removeAllViews(); hints.clear(); noticeView = null; resultScroll.visibility = View.VISIBLE }
    fun notice(text: String) {
        val notice = noticeView?.takeIf { it.parent === results } ?: style.label("", 12f, style.sub).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12)); tag = "glass_result"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            results.addView(this, 0); noticeView = this
        }
        notice.text = text; notice.background = style.glass(14, backgroundBlur)
    }
    fun message(text: String) {
        val label = style.label(text, 12f, style.sub).apply { setPadding(dp(12), dp(15), dp(12), dp(15)) }
        hints.add(label); results.addView(label)
    }
}
