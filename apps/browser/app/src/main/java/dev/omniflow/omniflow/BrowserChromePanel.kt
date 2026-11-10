package dev.omniflow.omniflow

import android.app.Activity
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import dev.omniflow.browser.R

/** Overlay on the EXISTING WebView container. Never re-creates tabs or playback. */
// Callback-owned overlay is constructed by BrowserActivity, never inflated from XML.
@SuppressLint("ViewConstructor")
internal class BrowserChromePanel(
    private val activity: Activity,
    private val onCommand: (String) -> Unit,
    private val onSubmit: (String, String?) -> Unit,
    private val onQuery: (String) -> Unit,
    private val onOpen: () -> Unit,
): FrameLayout(activity) {
    private fun dp(n: Int) = OmniNativeUi.dp(context,n)
    private var p=OmniPalette.current(context)
    private var state=BrowserUiState()
    val menuAnchor: View get()=toggle
    val isSearching get()=state.search
    val overlayOpen get()=state.search||state.menu
    val input=EditText(context)
    private val footer=LinearLayout(context)
    private val addressShell=LinearLayout(context)
    private var suggestionRows=emptyList<Triple<String,String,()->Unit>>()
    private val url=TextView(context)
    private val indicator=ImageButton(context)
    private val toggle=OmniNativeUi.iconButton(context,"grid","展开全部操作",p) {
        state=state.toggleMenu();renderState()
    }
    private val search=FrameLayout(context)
    private val searchTop=LinearLayout(context)
    private val results=LinearLayout(context)
    private val resultScroll=FloatingResultScroll(context) {closeSearch()}
    private val sources=LinearLayout(context)
    private val sourceScroll=HorizontalScrollView(context)
    private val menu=LinearLayout(context)
    private val menuBody=LinearLayout(context)
    private val menuScroll=ScrollView(context)
    private val scrim=View(context)
    private var urlValue=""
    private var mediaCount=0
    private var discoveryEnabled=true
    private var paintedIndicator: Boolean?=null
    private var paintedToggle: Boolean?=null
    private val footerRect=Rect()
    private var canBack=false
    private var canForward=false
    private var tabs=1
    private var suppressQuery=false
    private var selectedSource: String?=null
    private var automaticSourceLabel="浏览器"
    private var rules=emptyList<Pair<String,String>>()
    private var showSourceLabels=true
    private var sourceIcons=emptyMap<String,String>()
    private var scrollAccum=0
    private val buttons=linkedMapOf<String,TextView>()

    init {
        isClickable=false
        footer.orientation=LinearLayout.HORIZONTAL;footer.gravity=Gravity.CENTER_VERTICAL
        addressShell.apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            background=OmniNativeUi.background(context,p.glass,17,p.strongLine)
            elevation=dp(3).toFloat();setPadding(dp(4),0,dp(4),0)
        }
        indicator.apply {
            setPadding(dp(10),dp(10),dp(10),dp(10))
            setOnClickListener {onCommand(if(mediaCount>0)"media" else "adblock")}
        }
        addressShell.addView(indicator,LinearLayout.LayoutParams(dp(44),dp(44)))
        url.apply{gravity=Gravity.CENTER_VERTICAL;textSize=13f;setTextColor(p.secondary)
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            contentDescription="打开浏览器搜索";setOnClickListener{openSearch(false)}}
        addressShell.addView(url,LinearLayout.LayoutParams(0,dp(48),1f))
        addressShell.addView(toggle,LinearLayout.LayoutParams(dp(48),dp(48)))
        footer.addView(addressShell,LinearLayout.LayoutParams(0,dp(48),1f))
        // Non-interactive dimming never covers page gestures in the normal state.
        scrim.setBackgroundColor(0x25102018);scrim.setOnClickListener{state=state.copy(menu=false);renderState()}
        addView(scrim,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
        addView(search,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
        addView(footer,LayoutParams(LayoutParams.MATCH_PARENT,dp(56),Gravity.BOTTOM).apply{setMargins(dp(11),0,dp(11),dp(13))})
        search.apply{setBackgroundColor(p.screen);setOnClickListener{closeSearch()}}
        searchTop.apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;isClickable=true
            background=OmniNativeUi.background(context,p.glass,20,p.strongLine)
            setPadding(dp(5),dp(4),dp(9),dp(4))
        }
        searchTop.addView(OmniNativeUi.iconButton(context,"back","返回或收起操作",p){back()},
            LinearLayout.LayoutParams(dp(48),dp(48)))
        input.apply{background=null;setSingleLine(true);textSize=15f;setTextColor(p.text)
            setHintTextColor(p.muted);hint="搜索或输入网址";imeOptions=EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener{_,action,event->
                if(action==EditorInfo.IME_ACTION_SEARCH||action==EditorInfo.IME_ACTION_GO||
                    event?.keyCode==android.view.KeyEvent.KEYCODE_ENTER&&event.action==android.view.KeyEvent.ACTION_DOWN) {
                    onSubmit(text.toString(),selectedSource);true
                } else false
            }
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun afterTextChanged(s:Editable?){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    if(!suppressQuery&&state.search){
                        if(state.menu){state=state.copy(menu=false);renderState()}
                        onQuery(s?.toString().orEmpty())
                    }
                }
            })
        }
        searchTop.addView(input,LinearLayout.LayoutParams(0,dp(48),1f))
        search.addView(searchTop,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,Gravity.TOP).apply{
            setMargins(dp(12),dp(12),dp(12),0)})
        results.orientation=LinearLayout.VERTICAL;results.setPadding(dp(3),dp(4),dp(3),dp(12))
        resultScroll.isVerticalScrollBarEnabled=false;resultScroll.addView(results)
        search.addView(resultScroll,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT).apply{
            setMargins(dp(12),dp(80),dp(12),dp(71))})
        sources.orientation=LinearLayout.HORIZONTAL;sources.setPadding(dp(5),dp(5),dp(5),dp(5))
        sourceScroll.apply{isHorizontalScrollBarEnabled=false;background=OmniNativeUi.background(context,p.glass,17,p.strongLine)}
        sourceScroll.addView(sources)
        search.addView(sourceScroll,LayoutParams(LayoutParams.MATCH_PARENT,dp(56),Gravity.BOTTOM).apply{
            setMargins(dp(11),0,dp(11),dp(7))})
        menu.apply{
            orientation=LinearLayout.VERTICAL;isClickable=true;setPadding(dp(10),dp(10),dp(10),dp(10))
            background=OmniNativeUi.background(context,p.panel,19,p.strongLine);elevation=dp(10).toFloat()
        }
        val heading=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL}
        heading.addView(OmniNativeUi.label(context,"全部操作",14f,p.text),LinearLayout.LayoutParams(0,dp(48),1f))
        heading.addView(OmniNativeUi.iconButton(context,"close","收起全部操作",p){state=state.copy(menu=false);renderState()})
        menu.addView(heading)
        menuBody.orientation=LinearLayout.VERTICAL
        // The heading stays visible while actions use the remaining height in
        // landscape, split screen, or above the keyboard. LinearLayout measures
        // this viewport after the fixed heading; only the action rows scroll.
        menuScroll.apply {
            overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(menuBody)
        }
        menu.addView(menuScroll,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        addView(menu,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,Gravity.BOTTOM).apply{
            setMargins(dp(12),0,dp(12),dp(79))})
        paintMenu();setSources(emptyList());update("",false,false,1,0);renderState()
    }
    /** Same source ID and callback in either name or icon-only presentation. */
    fun setSources(value:List<Pair<String,String>>,
                   showLabels:Boolean=showSourceLabels,
                   icons:Map<String,String> = sourceIcons) {
        rules=value;showSourceLabels=showLabels;sourceIcons=icons;sources.removeAllViews()
        val all=listOf(null to automaticSourceLabel)+value.map{it.first as String? to it.second}
        for((id,name)in all){
            val surface=OmniNativeUi.background(context,
                if(id==selectedSource)p.accentSoft else Color.TRANSPARENT,10)
            val tile: View=if(showSourceLabels)TextView(context).apply{
                text=name;textSize=13f;gravity=Gravity.CENTER;setTextColor(p.text)
                setPadding(dp(14),dp(7),dp(14),dp(7));minimumHeight=dp(44)
                contentDescription=context.getString(R.string.browser_chrome_search_with,name);isFocusable=true
                background=surface
                setOnClickListener{selectedSource=id;onSubmit(input.text.toString(),id)}
            }else ImageView(context).apply{
                val glyph=if(id==null)"globe" else sourceIcons[id]
                    ?.takeIf{it in setOf("app", "globe", "search", "bookmark", "grid") && it!="app"} ?: "search"
                setImageDrawable(OmniGlyph(glyph,p.accent))
                setPadding(dp(11),dp(10),dp(11),dp(10))
                contentDescription=context.getString(R.string.browser_chrome_search_with,name);isFocusable=true
                background=surface
                setOnClickListener{selectedSource=id;onSubmit(input.text.toString(),id)}
            }
            sources.addView(tile,LinearLayout.LayoutParams(
                if(showSourceLabels)LayoutParams.WRAP_CONTENT else dp(48),dp(44)
            ).apply{rightMargin=dp(4)})
        }
    }
    fun replaceSuggestions(entries:List<Triple<String,String,()->Unit>>) {
        suggestionRows=entries
        results.removeAllViews()
        for((title,subtitle,action)in entries){
            val item=LinearLayout(context).apply{
                orientation=LinearLayout.VERTICAL;minimumHeight=dp(66)
                setPadding(dp(13),dp(11),dp(13),dp(11))
                background=OmniNativeUi.background(context,p.glass,18,p.line)
                setOnClickListener{action()}
            }
            item.addView(OmniNativeUi.label(context,title,14f,p.text).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
            item.addView(OmniNativeUi.label(context,subtitle,12f,p.secondary).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END})
            results.addView(item,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{bottomMargin=dp(10)})
        }
    }
    fun setAutomaticSourceLabel(label: String) { automaticSourceLabel = label }
    fun refreshPalette() {
        val next=OmniPalette.current(context)
        if(next==p)return
        p=next
        addressShell.background=OmniNativeUi.background(context,p.glass,17,p.strongLine)
        url.setTextColor(p.secondary)
        search.setBackgroundColor(p.screen)
        searchTop.background=OmniNativeUi.background(context,p.glass,20,p.strongLine)
        input.setTextColor(p.text);input.setHintTextColor(p.muted)
        (searchTop.getChildAt(0) as? ImageButton)?.setImageDrawable(OmniGlyph("back",p.text))
        sourceScroll.background=OmniNativeUi.background(context,p.glass,17,p.strongLine)
        menu.background=OmniNativeUi.background(context,p.panel,19,p.strongLine)
        val heading=menu.getChildAt(0) as LinearLayout
        (heading.getChildAt(0) as TextView).setTextColor(p.text)
        (heading.getChildAt(1) as ImageButton).setImageDrawable(OmniGlyph("close",p.text))
        val y=resultScroll.scrollY
        replaceSuggestions(suggestionRows);resultScroll.post{resultScroll.scrollTo(0,y)}
        setSources(rules)
        paintMenu() // Only first creation or an actual palette change rebuilds menu views.
        paintedIndicator=null;paintedToggle=null;paintIndicator();renderState()
    }
    fun showNotice(message: String) {
        if (!state.search) return
        val previous = results.findViewWithTag<View>("browser-search-notice")
        if (previous != null) results.removeView(previous)
        val notice = OmniNativeUi.label(context, message, 13f, p.text).apply {
            tag = "browser-search-notice"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = OmniNativeUi.background(context, p.wash, 13, p.strongLine)
        }
        results.addView(notice, 0, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
    }
    fun update(address:String,back:Boolean,forward:Boolean,tabCount:Int,found:Int) {
        if(urlValue!=address||url.text.isEmpty()){
            urlValue=address;url.text=address.ifBlank{"搜索或输入网址"}
        }
        if(canBack!=back){canBack=back;updateButton("back",back)}
        if(canForward!=forward){canForward=forward;updateButton("forward",forward)}
        if(tabs!=tabCount){tabs=tabCount;buttons["tabs"]?.text=context.getString(R.string.browser_chrome_tabs,tabs)}
        if(mediaCount!=found||paintedIndicator==null){mediaCount=found;paintIndicator()}
    }
    fun setDiscoveryEnabled(enabled: Boolean) {
        if(discoveryEnabled!=enabled){discoveryEnabled=enabled;paintIndicator()}
    }
    private fun updateButton(id:String,enabled:Boolean){
        buttons[id]?.apply{isEnabled=enabled;alpha=if(enabled)1f else .4f}
    }
    private fun paintIndicator(){
        val found=mediaCount>0
        if(paintedIndicator!=found){
            paintedIndicator=found
            indicator.setImageDrawable(OmniGlyph(if(found)"play" else "shield",if(found)Color.WHITE else p.secondary))
            indicator.background=OmniNativeUi.background(context,if(found)0xff26956b.toInt() else p.wash,12)
        }
        indicator.contentDescription=when{
            !discoveryEnabled->"媒体检测已关闭；查看网页防护"
            found->context.getString(R.string.browser_chrome_media_found,mediaCount)
            else->"尚未发现媒体；查看网页防护"
        }
    }
    fun openSearch(allActions:Boolean) {
        state=state.openSearch(allActions);selectedSource=null
        suppressQuery=true;input.setText(urlValue);input.selectAll();suppressQuery=false
        setSources(rules);renderState();onOpen();onQuery("")
        input.requestFocus();input.post{if(state.search)(context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT)}
    }
    fun closeSearch(){
        state=state.closeSearch();input.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken,0)
        renderState()
    }
    fun openMenu(){state=state.copy(menu=true,chromeHidden=false);renderState()}
    fun revealChrome(){state=state.revealChrome();renderState()}
    fun back():Boolean{val next=state.back()?:return false
        if(!next.search&&state.search)closeSearch() else {state=next;renderState()};return true}
    fun onScroll(delta:Int,atTop:Boolean){
        if(scrollAccum*delta<0)scrollAccum=0
        scrollAccum+=delta;val next=state.scrolled(scrollAccum,atTop)
        if(next!=state){state=next;scrollAccum=0;renderState()}
    }
    fun footerBounds():Rect=footerRect.also{
        it.setEmpty()
        if(!state.search&&!state.menu&&!state.chromeHidden)addressShell.getGlobalVisibleRect(it)
    }
    private fun renderState(){
        search.visibility=if(state.search)View.VISIBLE else View.GONE
        footer.visibility=if(state.search||state.chromeHidden)View.GONE else View.VISIBLE
        menu.visibility=if(state.menu)View.VISIBLE else View.GONE
        scrim.visibility=if(state.menu&&!state.search)View.VISIBLE else View.GONE
        toggle.contentDescription=if(state.menu)"收起全部操作" else "展开全部操作"
        if(paintedToggle!=state.menu){
            paintedToggle=state.menu
            toggle.setImageDrawable(OmniGlyph(if(state.menu)"close" else "grid",p.text))
        }
        val margin=dp(if(state.search)70 else 79)
        val params=menu.layoutParams as LayoutParams
        if(params.bottomMargin!=margin){params.bottomMargin=margin;menu.requestLayout()}
    }
    private fun paintMenu(){
        menuBody.removeAllViews();buttons.clear()
        val commands=listOf(Triple("back","后退","back"),Triple("forward","前进","forward"),
            Triple("refresh","刷新","refresh"),Triple("home","首页","home"),
            Triple("tabs",context.getString(R.string.browser_chrome_tabs,tabs),"grid"),Triple("history","历史","clock"),
            Triple("bookmark","收藏","bookmark"),Triple("reader","阅读模式","list"),
            Triple("media","媒体嗅探","play"),Triple("downloads","下载","download"),
            Triple("adblock","网页工具","shield"),Triple("settings","设置","settings"),
            Triple("share","分享网页","share"),Triple("site","站点权限","settings"),
            Triple("scripts","用户脚本","list"),Triple("sniffing","媒体检测","play"))
        for(chunk in commands.chunked(4)){
            val row=LinearLayout(context);row.orientation=LinearLayout.HORIZONTAL
            for((id,title,glyph)in chunk){
                val b=TextView(context).apply{
                    text=title;textSize=12f;gravity=Gravity.CENTER;setTextColor(p.text)
                    minimumHeight=dp(60);setPadding(dp(2),dp(7),dp(2),dp(7))
                    val d=OmniGlyph(glyph,p.accent);d.setBounds(0,0,dp(20),dp(20))
                    setCompoundDrawables(null,d,null,null);compoundDrawablePadding=dp(5)
                    background=OmniNativeUi.background(context,p.panel,13,p.line)
                    isEnabled=when(id){"back"->canBack;"forward"->canForward;else->true}
                    alpha=if(isEnabled)1f else .4f
                    setOnClickListener{state=state.copy(menu=false);renderState();onCommand(id)}
                };buttons[id]=b
                row.addView(b,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})
            };menuBody.addView(row)
        }
    }
}
