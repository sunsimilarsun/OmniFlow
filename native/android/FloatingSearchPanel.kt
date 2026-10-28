package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Native v0.12 search surface. No WebView, sample contacts, accounts or network.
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
    private val current: ImageButton = OmniNativeUi.iconButton(context,"globe","切换本次搜索来源",palette,onSourcePicker)
    private val sourceName = OmniNativeUi.label(context,"",12f,palette.secondary)
    private val ai = TextView(context)
    private val dock = HorizontalScrollView(context)
    private val hints = mutableListOf<TextView>()
    private var showSourceLabels = true
    private var selectedIcon: Drawable? = null

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { onDismiss() }
        surface.orientation=LinearLayout.HORIZONTAL;surface.gravity=Gravity.CENTER_VERTICAL
        surface.setPadding(dp(7),dp(6),dp(7),dp(6));surface.isClickable=true
        surface.elevation=dp(6).toFloat()
        current.layoutParams=LinearLayout.LayoutParams(dp(44),dp(48))
        surface.addView(current)
        input.apply {
            hint="搜索内容或输入指令";contentDescription="综合搜索：应用、内容库、备忘录、联系人与日历"
            setSingleLine(true);textSize=15f;background=null
            setPadding(dp(6),0,dp(3),0);imeOptions=EditorInfo.IME_ACTION_SEARCH
        }
        surface.addView(input,LinearLayout.LayoutParams(0,dp(48),1f))
        sourceName.apply{maxLines=1;maxWidth=dp(58);ellipsize=TextUtils.TruncateAt.END
            setPadding(0,0,dp(6),0)}
        surface.addView(sourceName)
        ai.apply {
            text="AI 搜索";textSize=12f;gravity=Gravity.CENTER
            setPadding(dp(9),0,dp(9),0);minimumHeight=dp(44)
            contentDescription="AI 搜索与指令";setOnClickListener { onAi() }
        }
        surface.addView(ai,LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,dp(44)))
        addView(surface,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,Gravity.TOP).apply {
            setMargins(dp(12),dp(17),dp(12),0)
        })
        results.orientation=LinearLayout.VERTICAL
        results.setPadding(dp(3),dp(4),dp(3),dp(16))
        resultScroll.apply{isVerticalScrollBarEnabled=false;isFillViewport=false;clipToPadding=false}
        resultScroll.addView(results)
        addView(resultScroll,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT).apply{
            setMargins(dp(9),dp(91),dp(9),dp(102))
        })
        sources.orientation=LinearLayout.HORIZONTAL;sources.gravity=Gravity.CENTER_VERTICAL
        sources.setPadding(dp(7),dp(7),dp(7),dp(7))
        dock.apply{isHorizontalScrollBarEnabled=false;isFillViewport=false;clipToOutline=true;elevation=dp(6).toFloat()}
        dock.addView(sources)
        addView(dock,LayoutParams(LayoutParams.MATCH_PARENT,dp(79),Gravity.BOTTOM).apply{
            setMargins(dp(12),0,dp(12),dp(7))
        })
        repaint()
    }

    fun setPalette(p: OmniPalette) {palette=p;repaint()}
    /** Names can be hidden visually, without removing accessibility or changing route IDs. */
    fun setSourceLabelVisibility(visible: Boolean) {
        showSourceLabels = visible
        sourceName.visibility = if (SourceDockPresentation.showTopName(visible,
                resources.configuration.screenWidthDp)) View.VISIBLE else View.GONE
        (dock.layoutParams as? LayoutParams)?.let {
            it.height = dp(SourceDockPresentation.dockHeightDp(visible))
            dock.layoutParams = it
        }
        (resultScroll.layoutParams as? LayoutParams)?.let {
            it.bottomMargin = dp(if (visible) 102 else 88)
            resultScroll.layoutParams = it
        }
    }
    private fun repaint() {
        surface.background=OmniNativeUi.background(context,palette.glass,20,palette.strongLine)
        dock.background=OmniNativeUi.background(context,palette.glass,16,palette.strongLine)
        input.setTextColor(palette.text);input.setHintTextColor(palette.muted)
        sourceName.setTextColor(palette.secondary)
        ai.setTextColor(palette.panel);ai.background=OmniNativeUi.background(context,palette.text,13)
        val aiGlyph = OmniGlyph("sparkle",palette.panel).apply { setBounds(0,0,dp(15),dp(15)) }
        ai.setCompoundDrawables(aiGlyph,null,null,null);ai.compoundDrawablePadding=dp(5)
        current.setImageDrawable(selectedIcon ?: OmniGlyph("globe",palette.accent))
        hints.forEach{it.setTextColor(palette.secondary)}
    }
    fun selected(name: String, glyph: String, appIcon: Drawable? = null) {
        sourceName.text=name;sourceName.visibility=if(SourceDockPresentation.showTopName(showSourceLabels,
            resources.configuration.screenWidthDp)) View.VISIBLE else View.GONE
        current.contentDescription="当前来源 $name，点击切换"
        selectedIcon=appIcon ?: OmniGlyph(glyph,palette.accent);current.setImageDrawable(selectedIcon)
    }
    fun sourceTile(name: String,glyph: String,selected: Boolean,appIcon: Drawable? = null,
                   showLabel: Boolean = true, onTap: () -> Unit,onLongPress: () -> Unit=onConfigure): View {
        val tile=LinearLayout(context).apply{
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
            contentDescription="使用 $name 搜索";isSelected=selected
            setPadding(dp(4),dp(5),dp(4),dp(3));minimumHeight=dp(if(showLabel)63 else 45)
            background=OmniNativeUi.background(context,if(selected)palette.panel else Color.TRANSPARENT,13)
            setOnClickListener{onTap()};setOnLongClickListener{onLongPress();true}
        }
        tile.addView(ImageView(context).apply{setImageDrawable(appIcon ?: OmniGlyph(glyph,palette.accent))},
            LinearLayout.LayoutParams(dp(23),dp(23)))
        if(showLabel)tile.addView(OmniNativeUi.label(context,name,12f,if(selected)palette.text else palette.secondary).apply{
            gravity=Gravity.CENTER;maxLines=1;ellipsize=TextUtils.TruncateAt.END
            if(selected)setTypeface(null,Typeface.BOLD)
        },LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{topMargin=dp(6)})
        tile.layoutParams=LinearLayout.LayoutParams(dp(63),LayoutParams.MATCH_PARENT).apply{rightMargin=dp(6)}
        return tile
    }
    fun finishSources(diagnostics: () -> Unit) {
        sources.addView(View(context).apply{setBackgroundColor(palette.strongLine)},
            LinearLayout.LayoutParams(dp(1),dp(35)).apply{leftMargin=dp(2);rightMargin=dp(8)})
        sources.addView(sourceTile("设置","settings",false,showLabel=showSourceLabels,
            onTap=onConfigure,onLongPress=diagnostics))
    }
    fun card(title: String,subtitle: String,kind: String,click: () -> Unit): View {
        val row=LinearLayout(context).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(72);setPadding(dp(12),dp(11),dp(12),dp(11))
            background=OmniNativeUi.background(context,palette.glass,18,palette.line)
            elevation=dp(3).toFloat();setOnClickListener{click()}
            contentDescription="$title，$subtitle"
        }
        row.addView(ImageView(context).apply{
            setImageDrawable(OmniGlyph(kind,palette.accent));setPadding(dp(8),dp(8),dp(8),dp(8))
            background=OmniNativeUi.background(context,palette.wash,12)
        },LinearLayout.LayoutParams(dp(38),dp(38)))
        val copy=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),0,dp(7),0)}
        copy.addView(OmniNativeUi.label(context,title,14f,palette.text).apply{
            setTypeface(null,Typeface.BOLD);maxLines=2;ellipsize=TextUtils.TruncateAt.END})
        copy.addView(OmniNativeUi.label(context,subtitle,12f,palette.secondary).apply{
            maxLines=2;ellipsize=TextUtils.TruncateAt.END;setPadding(0,dp(3),0,0)})
        row.addView(copy,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
        row.addView(ImageView(context).apply{setImageDrawable(OmniGlyph("forward",palette.muted))},
            LinearLayout.LayoutParams(dp(15),dp(15)))
        row.layoutParams=LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{bottomMargin=dp(10)}
        return row
    }
    fun clearResults() {results.removeAllViews();hints.clear();resultScroll.visibility=View.VISIBLE}
    fun message(text: String) {
        val label=OmniNativeUi.label(context,text,13f,palette.secondary).apply{setPadding(dp(12),dp(15),dp(12),dp(15))}
        hints.add(label);results.addView(label)
    }
}
