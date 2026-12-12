package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Transparent host, compact line tabs and query-only rectangular source buttons. */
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
    private var style = SearchProductStyle(context, palette, options)
    private var backgroundBlur = false
    private var resultMotion = false
    private var showSourceLabels = true
    private var activeResultScope = SearchResultScope.ALL
    private var onScopeChanged: (String) -> Unit = {}
    private var onMenu: () -> Unit = onConfigure
    private var buttonIcons: Map<String, String> = emptyMap()
    private val iconBinder = SearchButtonIconBinder(context)
    private var selectedIcon: Drawable? = null
    private var noticeView: TextView? = null
    private var keepInputNotice = false
    private val hints = mutableListOf<TextView>()
    private val column = LinearLayout(context)
    private val header = LinearLayout(context)
    private val surface = LinearLayout(context)
    val input = EditText(context)
    val sources = LinearLayout(context)
    val results = LinearLayout(context)
    val resultScroll = FloatingResultScroll(context, onDismiss)
    private val resultHost = SearchSwipeHost(context) { delta ->
        val index = SearchResultScope.choices.indexOfFirst { it.first == activeResultScope }
        val next = SearchCompactPolicy.nextIndex(index, delta, SearchResultScope.choices.size)
        if (next != index) onScopeChanged(SearchResultScope.choices[next].first)
    }
    private val current: ImageButton = OmniNativeUi.iconButton(context, "search", "默认搜索方式", palette, onSourcePicker)
    private val clear = OmniNativeUi.iconButton(context, "close", "清空输入", palette) {
        input.text.clear(); input.requestFocus()
    }
    private val ai = OmniNativeUi.iconButton(context, "sparkle", "交给已配置的 AI", palette, onAi)
    private val menu = OmniNativeUi.iconButton(context, "more", "搜索菜单", palette) { onMenu() }
    private val scopeSurface = FrameLayout(context)
    private val scopeTabs = SearchLineTabs(context, SearchResultScope.choices) { onScopeChanged(it) }
    private val dock = LinearLayout(context)
    private val sourceScroll = HorizontalScrollView(context)
    private val quickScroll = HorizontalScrollView(context)
    private val quickStrip = LinearLayout(context)
    private val quickBinder = SearchButtonIconBinder(context)
    private var quickRows = emptyList<SearchQuickActionStore.Entry>()
    private var quickIcons = emptyMap<String, String>()
    private var quickSelect: (SearchQuickActionStore.Entry) -> Unit = {}
    private var quickEdit: () -> Unit = {}
    private var quickDirty = false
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
        // Each category owns a surface. The viewport/gaps must remain transparent.
        scopeTabs.setSeparateGlass(true)
        scopeSurface.setBackgroundColor(Color.TRANSPARENT)
        scopeSurface.addView(scopeTabs, LayoutParams(-1, -1))
        header.addView(scopeSurface, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(4); bottomMargin = dp(6)
        })
        quickScroll.isHorizontalScrollBarEnabled = false
        quickStrip.orientation = LinearLayout.HORIZONTAL
        quickScroll.addView(quickStrip)
        quickScroll.visibility = View.GONE
        header.addView(quickScroll, LinearLayout.LayoutParams(-1, -2))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearInputNotice()
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (s.isNullOrEmpty()) { if (quickDirty) paintQuickActions() else bindQuickActionIcons() }
                if (!s.isNullOrEmpty() && quickScroll.visibility == View.VISIBLE) quickBinder.cancel()
                quickScroll.visibility = if (s.isNullOrEmpty() && quickRows.any { it.enabled }) View.VISIBLE else View.GONE
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        results.orientation = LinearLayout.VERTICAL
        results.setPadding(dp(13), 0, dp(13), dp(6))
        resultScroll.apply { isVerticalScrollBarEnabled = false; isFillViewport = false; clipToPadding = false }
        resultScroll.addView(results)
        resultHost.addView(resultScroll, LayoutParams(-1, -1))
        column.addView(resultHost, LinearLayout.LayoutParams(-1, 0, 1f))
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
            setPadding(dp(3), dp(3), dp(3), dp(3))
            contentDescription = "管理搜索来源与快捷入口"; isClickable = true; isFocusable = true
            setOnClickListener { onConfigure() }
        }
        manage.addView(manageIcon, LinearLayout.LayoutParams(dp(22), dp(22)))
        manageLabel.text = "管理"; manageLabel.gravity = Gravity.CENTER
        manage.addView(manageLabel, LinearLayout.LayoutParams(-1, -2))
        // Management is not a query source and can never become the default.
        dock.addView(manage, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) })
        column.addView(dock, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(13), dp(7), dp(13), dp(8))
        })
        repaint()
    }
    fun setMenuAction(action: () -> Unit) { onMenu = action }
    fun setButtonIcons(value: Map<String, String>) { buttonIcons = value.toMap(); bindButtonIcons() }
    fun cancelIconLoads() { iconBinder.cancel(); quickBinder.cancel() }
    fun setQuickActions(rows: List<SearchQuickActionStore.Entry>, icons: Map<String, String>,
                        select: (SearchQuickActionStore.Entry) -> Unit, edit: () -> Unit) {
        quickRows = rows.toList(); quickIcons = icons.toMap(); quickSelect = select; quickEdit = edit
        paintQuickActions()
    }
    private fun paintQuickActions() {
        // A resumed search may already contain shared/typed text. Defer action Views and image
        // decoding until the empty screen; action configuration never gates query scheduling.
        if (!input.text.isNullOrEmpty()) { quickDirty = true; quickScroll.visibility = View.GONE; quickBinder.cancel(); return }
        quickDirty = false
        quickBinder.cancel(); quickStrip.removeAllViews()
        quickRows.filter { it.enabled }.forEach { row ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; minimumHeight = dp(48)
                setPadding(dp(12), dp(4), dp(12), dp(4)); background = style.glass(12, false)
                isClickable = true; isFocusable = true; contentDescription = row.name
                setOnClickListener { quickSelect(row) }; setOnLongClickListener { quickEdit(); true }
            }
            val icon = ImageView(context)
            item.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
            item.addView(TextView(context).apply { text = row.name; textSize = style.sp(12f); setTextColor(style.ink)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(150); setPadding(dp(6), 0, 0, 0) })
            quickStrip.addView(item, LinearLayout.LayoutParams(-2, dp(48)).apply { rightMargin = dp(6); bottomMargin = dp(6) })
        }
        bindQuickActionIcons()
        quickScroll.visibility = if (input.text.isNullOrEmpty() && quickRows.any { it.enabled }) View.VISIBLE else View.GONE
    }
    private fun bindQuickActionIcons() {
        quickBinder.cancel()
        quickRows.filter { it.enabled }.forEachIndexed { index, row ->
            val view = quickStrip.getChildAt(index) as? LinearLayout ?: return@forEachIndexed
            val image = view.getChildAt(0) as? ImageView ?: return@forEachIndexed
            quickBinder.image(image, quickIcons[row.iconKey] ?: row.fallback, row.glyph, style.accent, 22,
                targetPackage = (if (row.kind == "app") row.target else row.owner).ifBlank { null })
        }
    }
    private fun bindButtonIcons() {
        iconBinder.cancel()
        iconBinder.image(clear, buttonIcons["button:clear"], SearchButtonIconPolicy.defaultGlyph("button:clear"), style.sub, 24)
        iconBinder.image(menu, buttonIcons["button:menu"], SearchButtonIconPolicy.defaultGlyph("button:menu"), style.sub, 24)
        iconBinder.image(ai, buttonIcons["button:ai"], SearchButtonIconPolicy.defaultGlyph("button:ai"), style.sub, 24)
        iconBinder.image(manageIcon, buttonIcons["button:manage"], SearchButtonIconPolicy.defaultGlyph("button:manage"), style.sub, 22)
        scopeTabs.iconLabels().forEach { (id, label) ->
            // No default category icon: retain the compact text-only design until customized.
            iconBinder.text(label, buttonIcons["category:$id"], null, style.accent, 18)
        }
    }
    override fun onDetachedFromWindow() { iconBinder.cancel(); quickBinder.cancel(); super.onDetachedFromWindow() }
    fun setSourceLongPressAction(action: () -> Unit) {
        current.setOnLongClickListener { action(); true }
    }
    fun setAiVisible(visible: Boolean) { ai.visibility = if (visible) View.VISIBLE else View.GONE }
    fun setSelectedIconDrawable(icon: Drawable) { selectedIcon = icon; current.setImageDrawable(icon) }
    fun setPalette(value: OmniPalette) { if (palette != value) { palette = value; repaint() } }
    fun setDisplayOptions(value: SearchDisplayOptions) { if (options != value) { options = value; repaint() } }
    fun setResultScope(scope: String, handler: (String) -> Unit) {
        activeResultScope = scope.takeIf(SearchResultScope::valid) ?: SearchResultScope.ALL
        onScopeChanged = handler
        scopeTabs.select(activeResultScope)
    }
    fun setBackgroundBlurEnabled(enabled: Boolean) {
        if (backgroundBlur == enabled) return
        backgroundBlur = enabled; repaint()
    }
    /** Keep the fixed controls blurred; moving rows use their existing translucent background.
     * This transition never rebinds icons or rebuilds the result views.
     */
    fun setResultMotion(moving: Boolean) {
        if (resultMotion == moving) return
        resultMotion = moving
        repaintResultBackgrounds()
    }
    private fun repaintResultBackgrounds() {
        forEachResultSurface { row ->
            row.background = style.glass(if (row === noticeView) 14 else 17, backgroundBlur && !resultMotion)
        }
    }
    /** Only direct cards and the two leaves of our shortcut rows are blur surfaces. */
    private fun forEachResultSurface(action: (View) -> Unit) {
        for (i in 0 until results.childCount) {
            val row = results.getChildAt(i)
            if (row.tag == "glass_result") action(row)
            else if (row.tag == "shortcut_grid_row" && row is ViewGroup) {
                for (column in 0 until minOf(2, row.childCount)) {
                    row.getChildAt(column).takeIf { it.tag == "glass_result" }?.let(action)
                }
            }
        }
    }
    fun setSourceLabelVisibility(visible: Boolean) {
        showSourceLabels = visible
        manageLabel.visibility = if (visible) View.VISIBLE else View.GONE
        dock.minimumHeight = dp(62)
    }
    private fun repaint() {
        style = SearchProductStyle(context, palette, options)
        surface.background = style.glass(21, backgroundBlur)
        scopeSurface.setBackgroundColor(Color.TRANSPARENT)
        scopeTabs.setBlurred(backgroundBlur)
        dock.background = style.glass(21, backgroundBlur)
        manage.background = style.glass(12, backgroundBlur)
        input.setTextColor(style.ink)
        input.setHintTextColor(if (backgroundBlur) style.quiet else style.sub)
        input.textSize = style.sp(14f)
        manageLabel.setTextColor(style.sub); manageLabel.textSize = style.sp(10f)
        manageIcon.setImageDrawable(SearchProductGlyph("plus", style.sub))
        clear.setImageDrawable(OmniGlyph("close", style.sub))
        menu.setImageDrawable(OmniGlyph("more", style.sub))
        ai.setImageDrawable(OmniGlyph("sparkle", style.sub))
        current.setImageDrawable(selectedIcon ?: OmniGlyph("search", style.accent))
        scopeTabs.applyStyle(style, options.reduceMotion)
        setSourceLabelVisibility(showSourceLabels)
        repaintResultBackgrounds()
        for (i in 0 until sources.childCount) sources.getChildAt(i).background = style.glass(12, backgroundBlur)
        hints.forEach { it.setTextColor(style.sub) }
        bindButtonIcons()
        paintQuickActions()
    }
    /** Search surfaces only; permission management belongs to settings. */
    fun glassSurfaces(): List<View> {
        val fixed = listOf<View>(surface, dock) + scopeTabs.glassSurfaces()
        if (resultMotion) return fixed
        return buildList {
            addAll(fixed)
            forEachResultSurface { add(it) }
        }
    }
    fun selected(name: String, glyph: String, appIcon: Drawable? = null) {
        current.contentDescription = "默认搜索方式 $name；有词时搜索，空输入选择默认，长按管理"
        selectedIcon = appIcon ?: OmniGlyph(glyph, style.accent)
        current.setImageDrawable(selectedIcon)
    }
    fun sourceTile(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
                   showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure): View =
        sourceTileWithIcon(name, glyph, selected, appIcon, showLabel, onTap, onLongPress, null)
    @Suppress("UNUSED_PARAMETER")
    fun sourceTileWithIcon(name: String, glyph: String, selected: Boolean, appIcon: Drawable? = null,
                          showLabel: Boolean = true, onTap: () -> Unit, onLongPress: () -> Unit = onConfigure,
                          bindIcon: ((ImageView) -> Unit)? = null, manualSearchPage: Boolean = false): View {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            minimumHeight = dp(48); minimumWidth = dp(if (showLabel) 64 else 48)
            setPadding(dp(if (showLabel) 10 else 12), 0, dp(if (showLabel) 10 else 12), 0)
            background = style.glass(12, backgroundBlur)
            isSelected = false; isClickable = true; isFocusable = true
            contentDescription = if (manualSearchPage) "打开搜索页，$name，在应用内输入关键词" else "立即使用 $name 搜索"
            setOnClickListener { onTap() }; setOnLongClickListener { onLongPress(); true }
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(appIcon ?: OmniGlyph(glyph, style.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(24), dp(24))); bindIcon?.invoke(icon)
        if (showLabel) tile.addView(style.label(name, 11f, style.sub).apply {
            gravity = Gravity.CENTER; maxLines = 1; maxWidth = dp(62); ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        tile.layoutParams = LinearLayout.LayoutParams(if (showLabel) -2 else dp(48), dp(48)).apply { rightMargin = dp(8) }
        return tile
    }
    fun finishSources(diagnostics: () -> Unit) { menu.setOnLongClickListener { diagnostics(); true } }
    fun card(title: String, subtitle: String, kind: String, click: () -> Unit): View =
        cardWithIcon(title, subtitle, kind, click = click)
    /** Compact shortcut leaf. Callers retain their exact click and long-press guards on this view. */
    fun shortcutCardWithIcon(title: String, source: String, kind: String,
                             bindIcon: ((ImageView) -> Unit)? = null, saveLabel: String? = null,
                             onSave: (() -> Unit)? = null, onMore: (() -> Unit)? = null, click: () -> Unit): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(104)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            tag = "glass_result"
            background = style.glass(17, backgroundBlur && !resultMotion)
            isClickable = true; isFocusable = true
            contentDescription = "$title，$source"
            setOnClickListener { click() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(OmniGlyph(kind, style.accent))
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = OmniNativeUi.background(context, style.wash, 10)
        }
        header.addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))
        bindIcon?.invoke(icon)
        header.addView(style.label(title, 13f, bold = true).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(7) })
        card.addView(header, LinearLayout.LayoutParams(-1, -2))
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(32)
        }
        footer.addView(style.label(source, 11f, style.sub).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (saveLabel != null) footer.addView(ImageButton(context).apply {
            tag = "result_save"
            setImageDrawable(if (onSave == null) OmniGlyph("bookmark", style.quiet)
                else SearchProductGlyph("plus", style.accent))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(13), dp(13), dp(13), dp(13))
            background = OmniNativeUi.touchFeedback(context, palette, 12)
            isEnabled = onSave != null; isFocusable = true
            contentDescription = "$title，$saveLabel"
            if (Build.VERSION.SDK_INT >= 26) tooltipText = saveLabel
            setOnClickListener { onSave?.invoke() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        if (onMore != null) footer.addView(moreButton(title, onMore), LinearLayout.LayoutParams(dp(48), dp(48)))
        card.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        return card
    }

    /** Consecutive shortcuts share a row; intervening full-width content ends the group. */
    fun addShortcutCard(card: View) {
        require(card.parent == null && card.tag == "glass_result") { "快捷方式卡片已经添加或类型不正确" }
        fun column(right: Boolean) = LinearLayout.LayoutParams(0, -1, 1f).apply {
            if (right) marginStart = dp(4) else marginEnd = dp(4)
        }
        val previous = results.getChildAt(results.childCount - 1) as? LinearLayout
        if (previous?.tag == "shortcut_grid_row" && previous.childCount == 2 &&
            previous.getChildAt(1).tag == "shortcut_grid_empty") {
            previous.removeViewAt(1)
            previous.addView(card, column(true))
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
            tag = "shortcut_grid_row"
            isClickable = false; isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(card, column(false))
            addView(Space(context).apply {
                tag = "shortcut_grid_empty"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, column(true))
        }
        results.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    /** Reorder existing leaf cards without rebuilding them or their icons. Only our bounded
     * two-cell row containers are reused; ordinary rows, links and headings stay full width. */
    fun reconcileResultCards(prefix: List<View>, cards: List<Pair<View, Boolean>>) {
        val usedRows = mutableSetOf<View>()
        val blocks = prefix.toMutableList()
        // Late batches must not erase a failure while the same query is still being edited.
        if (keepInputNotice) noticeView?.let { blocks.add(0, it) }
        fun move(parent: ViewGroup, child: View, index: Int, params: ViewGroup.LayoutParams) {
            if (child.parent === parent && parent.getChildAt(index) === child) {
                val old = child.layoutParams
                val unchanged = old === params || (old is LinearLayout.LayoutParams && params is LinearLayout.LayoutParams &&
                    old.width == params.width && old.height == params.height && old.weight == params.weight &&
                    old.gravity == params.gravity && old.marginStart == params.marginStart && old.marginEnd == params.marginEnd &&
                    old.leftMargin == params.leftMargin && old.rightMargin == params.rightMargin &&
                    old.topMargin == params.topMargin && old.bottomMargin == params.bottomMargin)
                if (!unchanged) child.layoutParams = params
                return
            }
            (child.parent as? ViewGroup)?.removeView(child)
            parent.addView(child, index.coerceAtMost(parent.childCount), params)
        }
        fun column(right: Boolean) = LinearLayout.LayoutParams(0, -1, 1f).apply {
            if (right) marginStart = dp(4) else marginEnd = dp(4)
        }
        var index = 0
        while (index < cards.size) {
            val (first, compact) = cards[index++]
            if (!compact) { blocks.add(first); continue }
            val second = cards.getOrNull(index)?.takeIf { it.second }?.first
            if (second != null) index++
            val row = sequenceOf(first.parent, second?.parent).filterIsInstance<LinearLayout>()
                .firstOrNull { it.tag == "shortcut_grid_row" && it !in usedRows }
                ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
                    tag = "shortcut_grid_row"
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                }
            usedRows.add(row)
            val right = second ?: (0 until row.childCount).map(row::getChildAt)
                .firstOrNull { it.tag == "shortcut_grid_empty" } ?: Space(context).apply {
                    tag = "shortcut_grid_empty"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            move(row, first, 0, column(false))
            move(row, right, 1, column(true))
            while (row.childCount > 2) row.removeViewAt(2)
            blocks.add(row)
        }
        // Remove stale cards/footer before any later frame adds new results.
        for (i in results.childCount - 1 downTo 0) {
            if (results.getChildAt(i) !in blocks) results.removeViewAt(i)
        }
        blocks.forEachIndexed { position, block ->
            move(results, block, position, block.layoutParams ?: LinearLayout.LayoutParams(-1, -2))
        }
        hints.clear()
        if (!keepInputNotice) noticeView = null
        resultScroll.visibility = View.VISIBLE
    }

    fun setResultCardEnabled(card: View, enabled: Boolean, canSave: Boolean) {
        fun visit(view: View) {
            view.isEnabled = enabled && (view.tag != "result_save" || canSave)
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(card)
    }
    fun cardWithIcon(title: String, subtitle: String, kind: String,
                     bindIcon: ((ImageView) -> Unit)? = null, saveLabel: String? = null,
                     onSave: (() -> Unit)? = null, onMore: (() -> Unit)? = null, click: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68); setPadding(dp(11), dp(10), dp(11), dp(10))
            tag = "glass_result"; background = style.glass(17, backgroundBlur && !resultMotion)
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
        if (saveLabel != null) {
            row.addView(style.button(saveLabel) { onSave?.invoke() }.apply {
                tag = "result_save"
                isEnabled = onSave != null
                contentDescription = "$title，$saveLabel"
            })
        } else if (onMore == null) {
            row.addView(ImageView(context).apply { setImageDrawable(SearchProductGlyph(if (kind == "calculator") "copy" else "forward", style.quiet)) },
                LinearLayout.LayoutParams(dp(15), dp(15)))
        }
        if (onMore != null) row.addView(moreButton(title, onMore), LinearLayout.LayoutParams(dp(48), dp(48)))
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return row
    }
    private fun moreButton(title: String, action: () -> Unit) = ImageButton(context).apply {
        tag = "result_more"
        setImageDrawable(OmniGlyph("menu", style.accent))
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = OmniNativeUi.touchFeedback(context, palette, 12)
        contentDescription = "$title，更多操作"
        if (Build.VERSION.SDK_INT >= 26) tooltipText = "更多操作"
        setOnClickListener { action() }
    }
    fun resultHeadingView(title: String, subtitle: String): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(8), dp(3), dp(9))
        }
        row.addView(style.label(title, 11f, style.sub), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(style.label(subtitle, 10f, style.sub))
        return row
    }
    fun resultHeading(title: String, subtitle: String) { results.addView(resultHeadingView(title, subtitle)) }
    fun clearResults(sameInput: Boolean = false) {
        if (!sameInput || !keepInputNotice) {
            results.removeAllViews()
            noticeView = null
            keepInputNotice = false
        } else {
            for (i in results.childCount - 1 downTo 0) {
                if (results.getChildAt(i) !== noticeView) results.removeViewAt(i)
            }
        }
        hints.clear()
        resultScroll.visibility = View.VISIBLE
    }
    fun clearInputNotice() {
        if (!keepInputNotice) return
        noticeView?.let { results.removeView(it) }
        noticeView = null
        keepInputNotice = false
    }
    fun notice(text: String, untilEdited: Boolean = false) {
        keepInputNotice = untilEdited
        val notice = noticeView?.takeIf { it.parent === results } ?: style.label("", 12f, style.sub).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12)); tag = "glass_result"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            results.addView(this, 0); noticeView = this
        }
        notice.text = text; notice.background = style.glass(14, backgroundBlur && !resultMotion)
    }
    fun message(text: String) {
        if (keepInputNotice && noticeView?.text == text) return
        val label = style.label(text, 12f, style.sub).apply { setPadding(dp(12), dp(15), dp(12), dp(15)) }
        hints.add(label); results.addView(label)
    }
}
