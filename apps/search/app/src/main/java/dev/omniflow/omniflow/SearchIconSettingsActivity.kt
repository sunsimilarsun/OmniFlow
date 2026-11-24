package dev.omniflow.omniflow

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*

/** Lists existing targets; all editing uses the same draft editor and icon authorities. */
class SearchIconSettingsActivity : Activity() {
    private data class Target(val key: String, val label: String, val detail: String,
                              val owner: String?, val fallback: String?, val value: String?,
                              val item: NativeLocalSearch.Item? = null)
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-icon-settings")
    private lateinit var filter: EditText
    private lateinit var rows: LinearLayout
    private lateinit var status: TextView
    private lateinit var binder: SearchButtonIconBinder
    private var resumed = false
    private var epoch = 0L
    private var page = 0
    private var targets = emptyList<Target>()
    private var snapshot: SearchEntryPresentation.Snapshot? = null
    private var overrides = emptyMap<String, String>()
    private var cleaning = false
    private var cleanupNotice = ""
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val p = OmniPalette.current(this)
        binder = SearchButtonIconBinder(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14),dp(12),dp(14),dp(12)); setBackgroundColor(p.screen)
        }
        body.addView(label("应用、入口与按钮图标",21f))
        body.addView(button("选择应用 · 别名、隐藏与图标") { SearchSettingsNavigation.personal(this,"apps") })
        body.addView(label("逐项选择图片、文字或已有图标；不会改变执行目标。",12f))
        body.addView(button("清理未使用图片") { cleanUnusedAssets() })
        filter = EditText(this).apply {
            hint = "筛选入口、按钮名称或包名"; setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            OmniNativeUi.styleGlassInput(this@SearchIconSettingsActivity,this,p)
            setText(state?.getString("filter").orEmpty())
        }
        body.addView(filter)
        status = label("正在读取…",12f); body.addView(status)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(this).apply { addView(rows) },LinearLayout.LayoutParams(-1,0,1f))
        body.addView(button("返回") { finish() })
        setContentView(body); OmniNativeUi.applySystemBarContrast(window,p.dark)
        page = state?.getInt("page") ?: 0
        filter.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { page=0; render() }
            override fun afterTextChanged(s:Editable?) {}
        })
        if (Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            body.setOnApplyWindowInsetsListener { view,insets ->
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime=insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(dp(14)+bars.left,dp(12)+bars.top,dp(14)+bars.right,dp(12)+maxOf(bars.bottom,ime.bottom))
                WindowInsets.CONSUMED
            }
        }
    }
    override fun onResume() { super.onResume(); resumed=true; reload() }
    override fun onPause() { resumed=false; epoch++; loader.cancel(); binder.cancel(); super.onPause() }
    override fun onDestroy() { loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    override fun onSaveInstanceState(out:Bundle) { out.putString("filter",filter.text.toString()); out.putInt("page",page); super.onSaveInstanceState(out) }
    private fun reload() {
        val token=++epoch
        loader.submit { current ->
            val result=runCatching {
                val data=SearchEntryPresentation.load(applicationContext)
                val overrides=SearchIconOverrides.read(applicationContext)
                val buttons=SearchButtonIconStore.read(applicationContext)
                val entries=data.rows.map { row ->
                    val fallback=row.rule?.let(SearchIconTarget::fallback)
                        ?: row.owner.takeIf(String::isNotBlank)?.let { "app:$it" }
                    Target(row.key,row.name,row.kindLabel+" · "+row.origin,row.owner,fallback,
                        SearchIconTarget.resolve(row.key,data.prefs,overrides,fallback,buttons), SearchAppearanceTargets.item(row))
                }
                val all = entries+SearchButtonIconPolicy.targets.map { (key,title) ->
                    Target(key,title,if(key.startsWith("category:")) "结果分类" else "首页按钮",null,SearchButtonIconPolicy.defaultGlyph(key),buttons[key])
                }
                Triple(all, data, overrides)
            }
            if(!current()) return@submit
            ui.post {
                if(!resumed || isFinishing || isDestroyed || token!=epoch) return@post
                result.onSuccess { targets=it.first; snapshot=it.second; overrides=it.third; render() }.onFailure {
                    targets=emptyList(); rows.removeAllViews(); status.text="读取失败，原设置未更改：${it.message}"
                }
            }
        }
    }
    private fun render() {
        if(!::rows.isInitialized) return
        binder.cancel(); rows.removeAllViews()
        val visible=targets.filter { SearchProductPolicy.matches(filter.text.toString(),listOf(it.label,it.detail,it.key)) }
        page=page.coerceIn(0,((visible.size-1).coerceAtLeast(0)/24))
        status.text="${visible.size} 项 · 第 ${page+1} 页" +
            if (cleanupNotice.isBlank()) "" else "\n$cleanupNotice"
        visible.drop(page*24).take(24).forEach { target ->
            val row=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
                minimumHeight=dp(64); setPadding(dp(10),dp(8),dp(10),dp(8))
                background=OmniNativeUi.glassBackground(this@SearchIconSettingsActivity,OmniPalette.current(this@SearchIconSettingsActivity),14,false)
                isClickable=true; isFocusable=true; contentDescription=target.label+"，编辑图标"
                setOnClickListener { if(resumed) SearchSettingsNavigation.editAppearance(this@SearchIconSettingsActivity,
                    target.key,target.label,target.owner,target.fallback) }
            }
            val image=ImageView(this)
            row.addView(image,LinearLayout.LayoutParams(dp(36),dp(36)))
            val data = snapshot
            if (target.item != null && data != null) binder.imageTarget(image,target.item,data.prefs,overrides,OmniPalette.current(this).text,34)
            else binder.image(image,target.value,target.fallback,OmniPalette.current(this).text,34)
            row.addView(LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL; setPadding(dp(10),0,0,0)
                addView(label(target.label,14f)); addView(label(target.detail,11f))
            },LinearLayout.LayoutParams(0,-2,1f))
            rows.addView(row,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(6) })
        }
        val nav=LinearLayout(this)
        nav.addView(button("上一页") { page--; render() }.apply { isEnabled=page>0 },LinearLayout.LayoutParams(0,-2,1f))
        nav.addView(button("下一页") { page++; render() }.apply { isEnabled=(page+1)*24<visible.size },LinearLayout.LayoutParams(0,-2,1f))
        rows.addView(nav)
    }
    private fun button(text:String,action:()->Unit)=Button(this).apply {
        this.text=text; textSize=13f; minHeight=dp(48)
        OmniNativeUi.styleGlassButton(this@SearchIconSettingsActivity,this,OmniPalette.current(this@SearchIconSettingsActivity))
        setOnClickListener { action() }
    }
    private fun cleanUnusedAssets() {
        if (!resumed || cleaning) return
        cleaning = true
        cleanupNotice = "正在核对已保存引用并清理未使用图片…"
        render()
        val job = SearchAsyncWorker.submit {
            val result = runCatching { SearchIconAssets.cleanup(applicationContext) }
            ui.post {
                cleaning = false
                if (isDestroyed || isFinishing) return@post
                cleanupNotice = result.fold({ "已清理 $it 张未使用图片；正在使用的图片保持不变。" },
                    { "清理未完成，已保存设置保持不变，可重试：${it.message}" })
                if (resumed) render()
            }
        }
        if (job == null) {
            cleaning = false; cleanupNotice = "后台任务繁忙，尚未清理，请重试"; render()
        }
    }
    private fun label(text:String,size:Float)=TextView(this).apply {
        this.text=text; textSize=size; setTextColor(OmniPalette.current(this@SearchIconSettingsActivity).text); setPadding(0,dp(4),0,dp(4))
    }
    private fun dp(n:Int)=OmniNativeUi.dp(this,n)
}
