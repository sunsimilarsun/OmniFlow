package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.widget.*

/** Independent management task with its own opaque surface and Recents card.
 * Does not keep the process alive or auto-request any privilege. Existing owners perform all writes.
 */
class SearchSettingsHubActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-settings-hub")
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private var resumed = false
    private var epoch = 0L
    private var busy = false
    private var options: SearchDisplayOptions? = null
    private var prefs: SearchUiPreferences? = null
    private var message = ""
    private var restoredScroll: Int? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        restoredScroll = state?.getInt("scroll", 0)
        scroll = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        scroll.addView(body); setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        render()
    }
    override fun onResume() { super.onResume(); resumed = true; reload() }
    override fun onPause() { resumed = false; epoch++; loader.cancel(); super.onPause() }
    override fun onDestroy() { loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) { out.putInt("scroll", scroll.scrollY); super.onSaveInstanceState(out) }

    private fun reload() {
        if (!resumed || busy) return
        val token = ++epoch
        loader.submit { current ->
            val appearance = runCatching { OmniUiPreferences.read(applicationContext) }
            val display = runCatching { SearchDisplayOptions.read(applicationContext) }
            if (!current()) return@submit
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                prefs = appearance.getOrNull(); options = display.getOrNull()
                message = listOfNotNull(appearance.exceptionOrNull()?.message, display.exceptionOrNull()?.message)
                    .joinToString("\n").let { if (it.isEmpty()) "" else "$it\n未重置原设置；授权、管理与恢复入口仍可使用。" }
                render()
            }
        }
    }
    private fun render() {
        val y = restoredScroll ?: scroll.scrollY; restoredScroll = null
        val p = OmniPalette.current(this, prefs?.theme ?: OmniUiPreferences.peek().theme)
        scroll.setBackgroundColor(p.screen); OmniNativeUi.applySystemBarContrast(window, p.dark)
        body.removeAllViews()
        label("Search 设置", 22f, p.text)
        label("独立设置任务 · 搜索页关闭后可从最近任务返回", 12f, p.secondary)
        if (message.isNotBlank()) label(message, 13f, p.secondary)
        action("回到搜索页", p) {
            startActivity(Intent(this, SearchMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        action("权限与能力", p) { SearchSettingsNavigation.access(this) }
        label("来源、图标与个性化", 17f, p.text)
        action("添加搜索与快捷入口", p) {
            startActivity(Intent(this, SearchCatalogActivity::class.java).putExtra("catalog_group", "shortcuts"))
        }
        action("来源与快捷入口", p) { SearchSettingsNavigation.product(this, "sources") }
        action("配置应用搜索填词", p) { startActivity(SearchPageSetupActivity.intent(this)) }
        action("高级 Intent、Shell 与配置导入", p) { SearchSettingsNavigation.advanced(this) }
        action("自定义快捷动作区", p) { SearchSettingsNavigation.actions(this) }
        action("扫一扫", p) { SearchSettingsNavigation.qr(this) }
        action("剪贴板分词与选词搜索", p) { SearchSettingsNavigation.words(this) }
        action("图片、文字与逐项图标", p) { SearchSettingsNavigation.icons(this) }
        action("应用别名、置顶与隐藏", p) { SearchSettingsNavigation.personal(this, "apps") }
        action("历史记录与隐私", p) { SearchSettingsNavigation.personal(this, "history") }
        action("系统固定与失效入口恢复", p) { SearchSettingsNavigation.personal(this, "pins") }
        label("显示与操作", 17f, p.text)
        options?.let { expected ->
            toggle("自动弹出搜索键盘", expected.keyboard, p) { enabled ->
                write { SearchDisplayOptions.update(applicationContext) {
                    require(it.keyboard == expected.keyboard) { "键盘偏好已改变，请重试" }; it.copy(keyboard = enabled)
                } }
            }
            toggle("减少分类切换动画", expected.reduceMotion, p) { enabled ->
                write { SearchDisplayOptions.update(applicationContext) {
                    require(it.reduceMotion == expected.reduceMotion) { "动画偏好已改变，请重试" }; it.copy(reduceMotion = enabled)
                } }
            }
        }
        prefs?.let { expected ->
            toggle("显示底部搜索按钮名称", expected.showSourceLabels, p) { enabled ->
                write { OmniUiPreferences.update(applicationContext) {
                    require(it.showSourceLabels == expected.showSourceLabels) { "名称显示偏好已改变，请重试" }
                    it.copy(showSourceLabels = enabled)
                } }
            }
        }
        action("主题、材质与文字大小", p) { SearchSettingsNavigation.product(this, "appearance") }
        label("数据与维护", 17f, p.text)
        action("备份、导入预览与冲突合并", p) { SearchSettingsNavigation.backup(this) }
        action("高级编辑与数据恢复", p) { startActivity(Intent(this, SearchSettingsActivity::class.java)) }
        label("图标是外观设置，不会改变搜索目标。系统可能回收后台进程，不承诺设置永久驻留。", 12f, p.secondary)
        action("关闭设置任务", p) {
            if (isTaskRoot) finishAndRemoveTask() else finish()
        }
        scroll.post { if (resumed && !isFinishing && !isDestroyed) scroll.scrollTo(0, y) }
    }
    private fun write(action: () -> Unit) {
        if (!resumed || busy) return
        busy = true; message = "正在保存…"; render()
        val job = SearchAsyncWorker.submit {
            val result = runCatching(action)
            ui.post {
                busy = false
                if (isFinishing || isDestroyed) return@post
                result.onFailure { message = it.message ?: "保存未确认，请重读核对" }
                if (resumed) {
                    // Do not lose a write failure behind an immediate successful read message.
                    if (result.isFailure) { render(); Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
                    reload()
                }
            }
        }
        if (job == null) { busy = false; message = "操作繁忙，未保存"; render() }
    }
    private fun toggle(title: String, checked: Boolean, p: OmniPalette, changed: (Boolean) -> Unit) {
        body.addView(CheckBox(this).apply {
            text = title; isChecked = checked; setTextColor(p.text); minHeight = dp(48)
            isEnabled = !busy
            setOnCheckedChangeListener { _, value -> if (resumed && !busy) changed(value) }
        }, LinearLayout.LayoutParams(-1, -2))
    }
    private fun action(title: String, p: OmniPalette, selected: () -> Unit) {
        body.addView(Button(this).apply {
            text = title; OmniNativeUi.styleGlassButton(this@SearchSettingsHubActivity, this, p)
            isEnabled = !busy; setOnClickListener { if (resumed && !busy) selected() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private fun label(text: String, size: Float, color: Int) {
        body.addView(TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color); setPadding(0, dp(12), 0, dp(6))
        })
    }
    private fun dp(n: Int) = OmniNativeUi.dp(this, n)
}
