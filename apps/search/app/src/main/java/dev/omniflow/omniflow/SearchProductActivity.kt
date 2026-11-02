package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import java.util.concurrent.Executors

/** Real settings hierarchy from Product UI 1.0. Deferred features have no actionable fake switches. */
class SearchProductActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var host: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var pageWindow: SearchGlassPageWindow
    private var section = "settings"
    private var prefs = SearchUiPreferences()
    private var product = SearchProductPreferences()
    private var rules = emptyList<NativeRouteStore.Rule>()
    private var staticCount: Int? = null
    private var problem: String? = null
    private var epoch = 0L
    private var busy = false
    private val palette get() = OmniPalette.current(this, prefs.theme)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        section = SearchProductPolicy.section(state?.getString("section") ?: intent.getStringExtra("section"))
        pageWindow = SearchGlassPageWindow(this) { palette }
        pageWindow.attach()
        host = SearchProductUi.column(this)
        setContentView(host)
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            host.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
        render()
    }
    override fun onSaveInstanceState(out: Bundle) { out.putString("section", section); super.onSaveInstanceState(out) }
    override fun onResume() { super.onResume(); reload() }
    override fun onDestroy() { epoch++; io.shutdown(); pageWindow.detach(); super.onDestroy() }
    private fun reload() {
        if (busy) return
        val id = ++epoch
        io.execute {
            val uiPrefs = runCatching { OmniUiPreferences.read(applicationContext) }
            val display = runCatching { SearchProductPreferencesStore.read(applicationContext) }
            val sources = runCatching { NativeRouteStore.loadAll(applicationContext) }
            val statics = runCatching { NativeStaticShortcutStore.load(applicationContext).size }
            ui.post {
                if (isFinishing || isDestroyed || id != epoch) return@post
                uiPrefs.onSuccess { prefs = it }; display.onSuccess { product = it }; sources.onSuccess { rules = it }
                staticCount = statics.getOrNull()
                problem = listOf(uiPrefs.exceptionOrNull(), display.exceptionOrNull(), sources.exceptionOrNull(), statics.exceptionOrNull())
                    .filterNotNull().joinToString("；") { it.message ?: it.javaClass.simpleName }.takeIf { it.isNotEmpty() }
                pageWindow.refresh(); render()
            }
        }
    }
    private fun go(target: String) { section = SearchProductPolicy.section(target); render() }
    private fun back() { if (section == "settings") finish() else go("settings") }
    @Deprecated("Legacy back callback remains supported for this Activity")
    override fun onBackPressed() { back() }
    private fun open(type: Class<out Activity>) {
        runCatching { startActivity(Intent(this, type)) }.onFailure { toast("页面无法打开：" + it.javaClass.simpleName) }
    }
    private fun render() {
        if (!::host.isInitialized) return
        host.removeAllViews()
        val heading = when (section) {
            "appearance" -> "外观"; "launch" -> "启动与返回"; "preferences" -> "搜索偏好"
            "diagnostics" -> "诊断与修复"; else -> "设置"
        }
        val sub = when (section) {
            "appearance" -> "透明背景 · 局部玻璃"; "launch" -> "新入口回搜索，正常回调继续原操作"
            "preferences" -> "默认来源与本机搜索范围"; "diagnostics" -> "实际配置与实现边界"; else -> "让搜索按你的习惯工作"
        }
        host.addView(SearchProductUi.header(this, heading, sub, palette, ::back))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = SearchProductUi.column(this).apply { setPadding(dp(14), 0, dp(14), dp(24)) }
        scroll.addView(body); host.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (problem != null) note("部分配置读取失败：$problem。原数据未覆盖。")
        when (section) {
            "appearance" -> appearancePage()
            "launch" -> launchPage()
            "preferences" -> preferencesPage()
            "diagnostics" -> diagnosticsPage()
            else -> settingsPage()
        }
        if (busy) note("正在保存，请稍候…")
    }
    private fun settingsPage() {
        heading("搜索与入口")
        row("来源与快捷入口", "${rules.size} 条来源规则 · 独立安全编辑与备份", "globe") { open(SearchSettingsActivity::class.java) }
        row("发现入口", "安装包静态声明、公开搜索协议与预置规则", "search") { open(SearchCatalogActivity::class.java) }
        row("快捷入口与诊断", "静态声明 ${staticCount?.toString() ?: "读取失败"} 条 · 系统与应用提供入口", "shortcut") { open(SearchShortcutsActivity::class.java) }
        row("搜索偏好", "默认来源、检索范围", "settings") { go("preferences") }
        row("启动与返回", "每次重新打开回搜索 · 最近任务隐藏", "app") { go("launch") }
        heading("界面与能力")
        row("外观", "主题、玻璃材质、文字大小与来源名称", "theme") { go("appearance") }
        row("权限与能力", "默认助手、系统快捷方式资格与 Root 身份诊断", "shield") { open(SearchAccessActivity::class.java) }
        heading("数据与维护")
        row("规则编辑与备份", "复用现有校验、并发保护、JSON 备份和损坏隔离", "settings") { open(SearchSettingsActivity::class.java) }
        row("诊断与修复", "最小化摘要与未实现能力说明", "shield") { go("diagnostics") }
    }
    private fun appearancePage() {
        heading("主题")
        body.addView(SearchProductUi.chips(this, listOf("light" to "浅色", "auto" to "跟随系统", "dark" to "深色"), prefs.theme.wire, palette) { mode ->
            save { OmniUiPreferences.update(applicationContext) { it.copy(theme = OmniThemeMode.parse(mode)) } }
        })
        heading("玻璃材质")
        body.addView(SearchProductUi.chips(this, listOf("thin" to "轻薄", "balanced" to "均衡", "highcontrast" to "高对比"), product.material, palette) { mode ->
            save { SearchProductPreferencesStore.update(applicationContext) { it.copy(material = mode) } }
        })
        note("材质设置作用于主搜索组件。系统模糊不可用时采用高对比半透明回退，空白始终透明；管理页保留稳定窗口。")
        heading("文字大小")
        body.addView(SearchProductUi.chips(this, listOf("100" to "标准", "115" to "较大", "130" to "大字体"), product.textPercent.toString(), palette) { percent ->
            save { SearchProductPreferencesStore.update(applicationContext) { it.copy(textPercent = percent.toInt()) } }
        })
        note("主搜索使用系统 sp 字号并叠加此比例。卡片按内容增高，输入法由系统提供。")
        toggle("搜索栏显示来源名称", "仅控制 Dock，输入框左侧始终只显示默认图标", prefs.showSourceLabels) {
            save { OmniUiPreferences.update(applicationContext) { p -> p.copy(showSourceLabels = it) } }
        }
    }
    private fun launchPage() {
        heading("每次打开，回到搜索")
        note("桌面或助手新入口清空旧查询与筛选。分享和处理文字仅预填；不自动向外部来源发送。")
        toggle("自动展开输入法", "仅新搜索会话请求键盘，授权和试运行返回不强制弹出", product.keyboard) { value ->
            save { SearchProductPreferencesStore.update(applicationContext) { it.copy(keyboard = value) } }
        }
        row("设置默认助手", "保留现有桌面，角色、服务和快捷访问分别核验", "shield") { open(SearchAccessActivity::class.java) }
        heading("这些返回继续原操作")
        note("权限授权、应用快捷方式选择和试运行返回保留原页面。旋转屏幕保留当前查询与类别；最近任务隐藏不是强制结束进程。")
        row("开始新搜索", "回到空搜索，不执行任何外部请求", "search") {
            startActivity(Intent(this, SearchMainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
    private fun preferencesPage() {
        val d = rules.firstOrNull { it.id == prefs.defaultRuleId }
        row("默认搜索来源", d?.name ?: "尚未明确设置／当前来源不可用", "globe") { chooseDefault() }
        row("管理本机数据范围", "应用、联系人与日程按需开启；不修改系统权限", "settings") { open(SearchSettingsActivity::class.java) }
        note("类别筛选只改变本机结果。点击 Dock 的搜索来源立即执行本次输入，不改变默认来源。@来源名 关键词仅指定本次提交。")
        row("编辑来源与别名", "保持当前规则格式与目标校验", "search") { open(SearchSettingsActivity::class.java) }
        note("本版未接入持久历史与在线建议，不展示不可生效的开关，也不发送逐字输入。")
    }
    private fun chooseDefault() {
        val available = rules.filter { it.enabled && it.acceptsQuery }
        if (available.isEmpty()) { toast("没有可设置为默认的搜索来源"); return }
        AlertDialog.Builder(this).setTitle("默认搜索来源").setItems(available.map { it.name }.toTypedArray()) { _, index ->
            val expected = available[index]
            save {
                // The default may become invalid later; normal dispatch still reports that, never falls back.
                val current = NativeRouteStore.loadAll(applicationContext).firstOrNull { it.id == expected.id }
                require(current != null && current == expected && current.enabled && current.acceptsQuery) { "来源已变化，请刷新后重选" }
                OmniUiPreferences.update(applicationContext) { it.copy(defaultRuleId = expected.id) }
            }
        }.setNegativeButton("取消", null).show()
    }
    private fun diagnosticsPage() {
        note("包名：$packageName\n系统 API：${Build.VERSION.SDK_INT}\n来源规则：${rules.size}\n已保存静态入口：${staticCount?.toString() ?: "读取失败"}\n显示材质：${product.material}\n输入法自动展开：${product.keyboard}")
        row("检查权限与系统资格", "以实际系统状态为准，不用页面开关冒充授权", "shield") { open(SearchAccessActivity::class.java) }
        row("检查快捷入口", "来源、数量、分页与不可用原因", "shortcut") { open(SearchShortcutsActivity::class.java) }
        row("复制诊断摘要", "不包含查询、联系人、截图或入口参数", "copy") {
            val summary = "OmniFlow Search\npackage=$packageName\napi=${Build.VERSION.SDK_INT}\nrules=${rules.size}\nstatic_refs=${staticCount ?: -1}\nmaterial=${product.material}\ntext_percent=${product.textPercent}\nconfiguration_read_error=${problem != null}\nqueries_included=false"
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Search 诊断", summary))
            toast("诊断摘要已复制")
        }
        heading("实现边界")
        note("静态发现、普通搜索和已有助手候选已接线；扫描候选不等于目标功能已验证。识屏、扫码、语音、历史、无障碍搜索、Shizuku 执行和 AI 交接尚未接入本版。Root 当前仅身份诊断。")
        note("本页显示运行环境与配置，不声明 Android 构建、真机效果或全部第三方接口已经通过验收。")
    }
    private fun save(work: () -> Any) {
        if (busy) return
        busy = true; epoch++; render()
        io.execute {
            val result = runCatching(work)
            ui.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                result.onFailure { toast("保存未完成：" + (it.message ?: it.javaClass.simpleName)) }
                result.onSuccess { toast("设置已保存") }; reload()
            }
        }
    }
    private fun heading(text: String) { body.addView(SearchProductUi.label(this, text, 12f, palette, true).apply { setPadding(dp(3), dp(17), 0, dp(9)) }) }
    private fun note(text: String) { body.addView(SearchProductUi.label(this, text, 12f, palette, true).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12)); background = SearchProductUi.glass(this@SearchProductActivity, palette, 14)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }) }
    private fun row(title: String, subtitle: String, icon: String, click: () -> Unit) {
        body.addView(SearchProductUi.actionRow(this, title, subtitle, icon, palette) { if (!busy) click() })
    }
    private fun toggle(title: String, subtitle: String, checked: Boolean, changed: (Boolean) -> Unit) {
        body.addView(Switch(this).apply {
            text = "$title\n$subtitle"; textSize = 12f; setTextColor(SearchProductUi.ink(palette)); minHeight = dp(64)
            setPadding(dp(12), dp(10), dp(12), dp(10)); background = SearchProductUi.glass(this@SearchProductActivity, palette, 18)
            isChecked = checked; isEnabled = !busy; setOnCheckedChangeListener { _, value -> changed(value) }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    private fun toast(text: String) { if (!isFinishing && !isDestroyed) Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    private fun dp(value: Int) = SearchProductUi.dp(this, value)
}
