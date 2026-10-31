package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Native glass search surface. No WebView, sample contacts, accounts or network.
 * The host owns queries, source execution, permissions and lifecycle. */
internal class FloatingSearchPanel(
    context: Context,
    private val onDismiss: () -> Unit,
    private val onSourcePicker: () -> Unit,
    private val onConfigure: () -> Unit,
    private val onAi: () -> Unit,
): FrameLayout(context) {
    private fun dp(n: Int) = OmniNativeUi.dp(context,n)
    private var palette: OmniPalette = OmniPalette.current(context)
    private val surface = LinearLayout(context)
    val input = EditText(context)
    val sources = LinearLayout(context)
    val results = LinearLayout(context)
    val resultScroll = FloatingResultScroll(context,onDismiss)
    private val current: ImageButton = OmniNativeUi.iconButton(context,"search","使用默认搜索方式立即搜索",palette,onSourcePicker)
    private val sourceName = OmniNativeUi.label(context,"",12f,palette.secondary)
    private val clear = OmniNativeUi.iconButton(context,"close","清空搜索词",palette) {
        input.text.clear()
        input.requestFocus()
    }
    private val ai = TextView(context)
    private val dock = LinearLayout(context)
    private val sourceScroll = HorizontalScrollView(context)
    private val helperRow = LinearLayout(context)
    private val helperText = OmniNativeUi.label(context, "本机搜索", 12f, palette.secondary)
    private val scopeSettings = OmniNativeUi.label(context, "范围与权限  ›", 12f, palette.secondary)
    private val scopeScroll = HorizontalScrollView(context)
    private val scopeItems = LinearLayout(context)
    private var activeResultScope = SearchResultScope.ALL
    private var onScopeChanged: (String) -> Unit = { }
    private val menuButton = OmniNativeUi.iconButton(
        context,"menu","搜索菜单",palette) { onMenu() }
    private val hints = mutableListOf<TextView>()
    private var noticeView: TextView? = null
    private var showSourceLabels = true
    private var selectedIcon: Drawable? = null
    private var backgroundBlur = false
    private var onMenu: () -> Unit = onConfigure
    val selectedIconView: ImageView get() = current
    fun setAiVisible(visible: Boolean) { ai.visibility = if (visible) View.VISIBLE else View.GONE }
    fun setMenuAction(action: () -> Unit) { onMenu = action }
    fun setSelectedIconDrawable(icon: Drawable) { selectedIcon = icon; current.setImageDrawable(icon) }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { onDismiss() }
        surface.orientation=LinearLayout.HORIZONTAL;surface.gravity=Gravity.CENTER_VERTICAL
        surface.setPadding(dp(7),dp(6),dp(7),dp(6));surface.isClickable=true
        surface.elevation=dp(2).toFloat()
        current.layoutParams=LinearLayout.LayoutParams(dp(48),dp(48))
        surface.addView(current)
        input.apply {
            hint="搜索应用、联系人…";contentDescription="搜索关键词输入框"
            setSingleLine(true);textSize=17f;background=null
            setPadding(dp(6),0,dp(3),0);imeOptions=EditorInfo.IME_ACTION_SEARCH
        }
        surface.addView(input,LinearLayout.LayoutParams(0,dp(48),1f))
        sourceName.apply{maxLines=1;maxWidth=dp(58);ellipsize=TextUtils.TruncateAt.END
            setPadding(0,0,dp(6),0)}
        surface.addView(sourceName)
        clear.visibility = View.GONE
        clear.layoutParams = LinearLayout.LayoutParams(dp(48),dp(48))
        surface.addView(clear)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        ai.apply {
            text="AI 搜索";textSize=12f;gravity=Gravity.CENTER
            setPadding(dp(10),0,dp(10),0);minimumHeight=dp(48);minimumWidth=dp(48)
            contentDescription="AI 搜索与指令";setOnClickListener { onAi() }
        }
        surface.addView(ai,LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,dp(48)))
        surface.addView(menuButton,LinearLayout.LayoutParams(dp(48),dp(48)))
        addView(surface,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,Gravity.TOP).apply {
            setMargins(dp(16),dp(12),dp(16),0)
        })
        helperRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), 0, dp(5), 0)
            addView(helperText, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                helperText.gravity = Gravity.CENTER_VERTICAL
            })
            scopeSettings.apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), 0, dp(4), 0)
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                contentDescription = "管理本机搜索范围和权限"
                setOnClickListener { onConfigure() }
            }
            addView(scopeSettings, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(48)))
        }
        addView(helperRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48), Gravity.TOP).apply {
            setMargins(dp(18), dp(74), dp(18), 0)
        })
        scopeScroll.apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            setPadding(dp(3), 0, dp(3), 0)
            addView(scopeItems, ViewGroup.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(scopeScroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(52), Gravity.TOP).apply {
            setMargins(dp(13), dp(122), dp(13), 0)
        })
        renderResultScopeChips()
        results.orientation=LinearLayout.VERTICAL
        results.setPadding(dp(3),dp(4),dp(3),dp(16))
        resultScroll.apply{isVerticalScrollBarEnabled=false;isFillViewport=false;clipToPadding=false}
        resultScroll.addView(results)
        addView(resultScroll,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT).apply{
            setMargins(dp(13),dp(178),dp(13),dp(102))
        })
        sources.orientation=LinearLayout.HORIZONTAL;sources.gravity=Gravity.CENTER_VERTICAL
        sources.setPadding(dp(2),0,dp(2),0)
        sourceScroll.apply{isHorizontalScrollBarEnabled=false;isFillViewport=false}
        sourceScroll.addView(sources,ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.MATCH_PARENT))
        dock.apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(6),dp(7),dp(6),dp(7));clipToOutline=true;elevation=dp(2).toFloat()}
        dock.addView(sourceScroll,LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
        addView(dock,LayoutParams(LayoutParams.MATCH_PARENT,dp(79),Gravity.BOTTOM).apply{
            setMargins(dp(16),0,dp(16),dp(10))
        })
        setSourceLabelVisibility(true)
        repaint()
    }

    fun setPalette(p: OmniPalette) {palette=p;repaint()}
    fun setResultScope(scope: String, handler: (String) -> Unit) {
        activeResultScope = if (SearchResultScope.valid(scope)) scope else SearchResultScope.ALL
        onScopeChanged = handler
        renderResultScopeChips()
    }

    private fun renderResultScopeChips() {
        scopeItems.removeAllViews()
        for ((key, title) in SearchResultScope.choices) {
            val selected = key == activeResultScope
            val chip = TextView(context).apply {
                text = title
                textSize = 13f
                gravity = Gravity.CENTER
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(12), 0, dp(12), 0)
                setTextColor(if (selected) palette.accent else palette.secondary)
                background = OmniNativeUi.background(context,
                    if (selected) palette.accentSoft else palette.glass, 16,
                    if (selected) palette.strongLine else palette.line)
                foreground = OmniNativeUi.touchFeedback(context, palette, 16)
                isClickable = true
                isFocusable = true
                isSelected = selected
                contentDescription = "本机结果筛选：" + title
                setOnClickListener {
                    if (activeResultScope != key) {
                        activeResultScope = key
                        renderResultScopeChips()
                        onScopeChanged(key)
                    }
                }
            }
            scopeItems.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply {
                rightMargin = dp(6)
            })
        }
    }
    fun setBackgroundBlurEnabled(enabled: Boolean) {
        if (backgroundBlur == enabled) return
        backgroundBlur = enabled
        repaint()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        val widthDp = (w / resources.displayMetrics.density).toInt()
        // The visual default source name is deliberately omitted, as in the Demo.
        sourceName.visibility = View.GONE
        ai.text = if(widthDp < 360 || resources.configuration.fontScale > 1.2f) "AI" else "AI 搜索"
        // Short IME/landscape windows give results priority over secondary chrome.
        val compact = h in 1 until dp(480)
        val tiny = h in 1 until dp(300)
        helperRow.visibility = if (compact) View.GONE else View.VISIBLE
        scopeScroll.visibility = if (tiny) View.GONE else View.VISIBLE
        // At keyboard height the heading must not displace the first tappable result.
        for (i in 0 until results.childCount) {
            val child = results.getChildAt(i)
            if (child.tag == "result_heading") child.visibility = if (tiny) View.GONE else View.VISIBLE
        }
        if (tiny != (oldh in 1 until dp(300))) setSourceLabelVisibility(showSourceLabels)
        (scopeScroll.layoutParams as? LayoutParams)?.let {
            it.topMargin = dp(if (compact) 82 else 122)
            scopeScroll.layoutParams = it
        }
        (resultScroll.layoutParams as? LayoutParams)?.let {
            it.topMargin = dp(if (tiny) 82 else if (compact) 138 else 178)
            resultScroll.layoutParams = it
        }
        // Keep the same reading column on tablets and landscape windows.
        // The parent has already consumed system/IME insets.
        val inset = maxOf(dp(16), (w - dp(640)) / 2)
        listOf(surface, dock, helperRow, scopeScroll, resultScroll).forEach { view ->
            val extra = when (view) {
                helperRow -> dp(2)
                scopeScroll, resultScroll -> -dp(3)
                else -> 0
            }
            (view.layoutParams as? LayoutParams)?.let {
                it.leftMargin = inset + extra
                it.rightMargin = inset + extra
                view.layoutParams = it
            }
        }
    }
    /** Names can be hidden visually, without removing accessibility or changing route IDs. */
    fun setSourceLabelVisibility(visible: Boolean) {
        showSourceLabels = visible
        sourceName.visibility = View.GONE
        val height = SourceDockPresentation.dockHeightDp(visible) + labelExtraDp(visible)
        (dock.layoutParams as? LayoutParams)?.let {
            it.height = dp(height)
            dock.layoutParams = it
        }
        (resultScroll.layoutParams as? LayoutParams)?.let {
            it.bottomMargin = dp(height + if (this.height in 1 until dp(300)) 16 else 26)
            resultScroll.layoutParams = it
        }
    }
    private fun labelExtraDp(visible: Boolean) = if(visible)
        ((resources.configuration.fontScale - 1f).coerceAtLeast(0f) * 16f + .5f).toInt() else 0
    private fun repaint() {
        surface.background=OmniNativeUi.glassBackground(context,palette,SearchLayoutPolicy.BAR_RADIUS_DP,backgroundBlur)
        dock.background=OmniNativeUi.glassBackground(context,palette,SearchLayoutPolicy.BAR_RADIUS_DP,backgroundBlur)
        input.setTextColor(palette.text);input.setHintTextColor(palette.muted)
        helperText.setTextColor(palette.secondary)
        scopeSettings.setTextColor(palette.secondary)
        scopeSettings.background = OmniNativeUi.touchFeedback(context, palette, 12)
        renderResultScopeChips()
        sourceName.setTextColor(palette.secondary)
        ai.setTextColor(palette.panel);ai.background=OmniNativeUi.background(context,palette.text,13)
        val aiGlyph = OmniGlyph("sparkle",palette.panel).apply { setBounds(0,0,dp(15),dp(15)) }
        ai.setCompoundDrawables(aiGlyph,null,null,null);ai.compoundDrawablePadding=dp(5)
        current.setImageDrawable(selectedIcon ?: OmniGlyph("search",palette.accent))
        current.background = OmniNativeUi.background(context, palette.accentSoft, 16)
        current.foreground = OmniNativeUi.touchFeedback(context, palette, 16)
        clear.background = OmniNativeUi.touchFeedback(context, palette, 16)
        menuButton.background = OmniNativeUi.touchFeedback(context, palette, 16)
        clear.setImageDrawable(OmniGlyph("close",palette.secondary))
        // Demo v0.21 uses a quiet overflow menu rather than a hamburger.
        menuButton.setImageDrawable(OmniGlyph("more",palette.secondary))
        for(i in 0 until results.childCount) {
            val child=results.getChildAt(i)
            if(child.tag == "glass_result") child.background =
                if (child.isClickable) OmniNativeUi.interactiveGlassBackground(context,palette,SearchLayoutPolicy.RESULT_RADIUS_DP,backgroundBlur)
                else OmniNativeUi.glassBackground(context,palette,16,backgroundBlur)
        }
        hints.forEach{it.setTextColor(palette.secondary)}
    }
    fun selected(name: String, glyph: String, appIcon: Drawable? = null) {
        sourceName.text=name
        sourceName.visibility = View.GONE
        current.contentDescription="默认搜索方式 $name，点击立即搜索"
        selectedIcon=appIcon ?: OmniGlyph(glyph,palette.accent);current.setImageDrawable(selectedIcon)
    }
    fun sourceTile(name: String,glyph: String,selected: Boolean,appIcon: Drawable? = null,
                   showLabel: Boolean = true, onTap: () -> Unit,onLongPress: () -> Unit=onConfigure): View =
        sourceTileWithIcon(name,glyph,selected,appIcon,showLabel,onTap,onLongPress,null)

    fun sourceTileWithIcon(name: String,glyph: String,selected: Boolean,appIcon: Drawable? = null,
                   showLabel: Boolean = true, onTap: () -> Unit,onLongPress: () -> Unit=onConfigure,
                   bindIcon: ((ImageView) -> Unit)? = null): View {
        val tile=LinearLayout(context).apply{
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
            contentDescription="立即使用 $name 搜索";isSelected=false
            setPadding(dp(4),dp(5),dp(4),dp(3));minimumHeight=dp((if(showLabel)63 else 48)+labelExtraDp(showLabel))
            background=OmniNativeUi.touchFeedback(context,palette,16)
            isFocusable = true
            setOnClickListener{onTap()};setOnLongClickListener{onLongPress();true}
        }
        val icon=ImageView(context).apply{scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(appIcon ?: OmniGlyph(glyph,palette.accent))}
        tile.addView(icon,LinearLayout.LayoutParams(dp(24),dp(24)))
        bindIcon?.invoke(icon)
        if(showLabel)tile.addView(OmniNativeUi.label(context,name,12f,palette.secondary).apply{
            gravity=Gravity.CENTER;maxLines=1;ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{topMargin=dp(6)})
        tile.layoutParams=LinearLayout.LayoutParams(dp(63),LayoutParams.MATCH_PARENT).apply{rightMargin=dp(6)}
        return tile
    }
    /** Non-search controls stay beside the input, never in the search-action dock. */
    fun finishSources(diagnostics: () -> Unit) {
        menuButton.setOnLongClickListener { diagnostics(); true }
    }
    fun card(title: String,subtitle: String,kind: String,click: () -> Unit): View =
        cardWithIcon(title,subtitle,kind,null,click)

    fun cardWithIcon(title: String,subtitle: String,kind: String,
             bindIcon: ((ImageView) -> Unit)? = null, click: () -> Unit): View {
        val row=LinearLayout(context).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(76);setPadding(dp(14),dp(12),dp(14),dp(12))
            tag="glass_result"
            background=OmniNativeUi.interactiveGlassBackground(context,palette,SearchLayoutPolicy.RESULT_RADIUS_DP,backgroundBlur)
            elevation=dp(1).toFloat();setOnClickListener{click()}
            isFocusable = true
            contentDescription="$title，$subtitle"
        }
        val icon=ImageView(context).apply{
            scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(OmniGlyph(kind,palette.accent));setPadding(dp(9),dp(9),dp(9),dp(9))
            background=OmniNativeUi.background(context,palette.wash,14)
        }
        row.addView(icon,LinearLayout.LayoutParams(dp(44),dp(44)))
        bindIcon?.invoke(icon)
        val copy=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),0,dp(8),0)}
        copy.addView(OmniNativeUi.label(context,title,15f,palette.text).apply{
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            maxLines=2;ellipsize=TextUtils.TruncateAt.END})
        copy.addView(OmniNativeUi.label(context,subtitle,12f,palette.secondary).apply{
            maxLines=2;ellipsize=TextUtils.TruncateAt.END;setPadding(0,dp(3),0,0)})
        row.addView(copy,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
        row.addView(ImageView(context).apply{
            setImageDrawable(OmniGlyph("forward",palette.muted))
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },
            LinearLayout.LayoutParams(dp(15),dp(15)))
        row.layoutParams=LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{bottomMargin=dp(SearchLayoutPolicy.RESULT_GAP_DP)}
        return row
    }
    fun resultHeading(title: String, note: String = "") {
        val header = LinearLayout(context).apply {
            tag = "result_heading"
            visibility = if (this@FloatingSearchPanel.height in 1 until dp(300)) View.GONE else View.VISIBLE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(12))
        }
        header.addView(OmniNativeUi.label(context, title, 13f, palette.text).apply {
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (note.isNotBlank()) header.addView(OmniNativeUi.label(
            context, note, 11f, palette.secondary))
        results.addView(header)
    }

    fun clearResults() {
        results.removeAllViews()
        hints.clear()
        noticeView = null
        resultScroll.visibility = View.VISIBLE
    }

    /** Reuse a non-modal status card instead of obstructing the search input. */
    fun notice(text: String) {
        val notice = noticeView?.takeIf { it.parent === results } ?: OmniNativeUi.label(
            context, "", 13f, palette.secondary).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = OmniNativeUi.glassBackground(context, palette, 14, backgroundBlur)
            tag = "glass_result"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            results.addView(this, 0)
            noticeView = this
        }
        notice.text = text
        notice.setTextColor(palette.secondary)
        notice.background = OmniNativeUi.glassBackground(context, palette, 14, backgroundBlur)
    }

    fun message(text: String) {
        val label=OmniNativeUi.label(context,text,13f,palette.secondary).apply{
            setPadding(dp(18),dp(20),dp(18),dp(20))
            minimumHeight=dp(64)
            gravity=Gravity.CENTER_VERTICAL
            background=OmniNativeUi.glassBackground(context,palette,16,backgroundBlur)
            tag="glass_result"
            setLineSpacing(dp(3).toFloat(),1f)
        }
        hints.add(label);results.addView(label)
    }
}
