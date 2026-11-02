package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** Permission changes are user-driven; unsupported backends are never shown as enabled. */
class SearchAccessActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var root: ScrollView
    private lateinit var rows: LinearLayout
    private lateinit var glass: SearchComponentGlass
    private var generation = 0L
    private var state: SearchAssistantAccess.State? = null
    private var rootBusy = false
    private var rootMessage = "尚未检查；不会自动申请 Root。"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OmniNativeUi.applySystemBarContrast(window, OmniPalette.current(this).dark)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }
        root = ScrollView(this).apply { addView(rows); setBackgroundColor(Color.TRANSPARENT) }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        glass = SearchComponentGlass(this, root, {
            (0 until rows.childCount).map(rows::getChildAt)
        }) { }
        render()
    }
    override fun onResume() { super.onResume(); glass.start(); refresh() }
    override fun onPause() { glass.stop(); super.onPause() }
    override fun onDestroy() { generation++; worker.shutdownNow(); ui.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun refresh() {
        val epoch = ++generation
        NativeShortcutSearch.invalidate()
        worker.execute {
            val result = SearchAssistantAccess.inspect(applicationContext)
            ui.post {
                if (!isFinishing && !isDestroyed && epoch == generation) { state = result; render() }
            }
        }
    }
    @Deprecated("Activity result API for standalone minSdk24 app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SearchAssistantAccess.REQUEST_ROLE) {
            refresh()
            ui.postDelayed({ if (!isFinishing && !isDestroyed) refresh() }, 700L)
        }
    }
    private fun render() {
        rows.removeAllViews()
        section("权限与工作模式", "普通搜索始终可用。系统角色与高权限不是同一件事；设置角色后会重新核查真实能力。") {
            button(this, "返回") { finish() }
        }
        val current = state
        section("普通模式 · 可用", "应用、公开搜索来源和已保存入口不要求 Root、默认桌面或默认助手。联系人、日程仍单独授权。")
        section("默认助手 · 文字助手", if (current == null) "正在检查系统状态…" else buildString {
            append("助手角色：")
            append(if (Build.VERSION.SDK_INT < 29) "旧系统通过服务资格判断" else if (current.roleQueryFailed)
                "查询失败" else if (current.roleHeld) "已选择" else "未选择")
            append("\n交互服务：${if (current.voiceActive) "已激活" else "未激活"}")
            append("\n快捷方式资格：${hostLabel(current.hostStatus)}")
            append("\n不更换现有桌面，不录音，不接收当前屏幕文字或截图。设置为默认助手会替换原默认助手。")
        }) {
            button(this, "设置为默认助手") {
                AlertDialog.Builder(this@SearchAccessActivity).setTitle("设置 Search 为默认助手？")
                    .setMessage("将打开系统选择界面。Search 提供文字搜索，不提供语音识别或热词唤醒；原默认助手会被替换，桌面不变。")
                    .setPositiveButton("打开系统选择") { _, _ ->
                        runCatching { SearchAssistantAccess.request(this@SearchAccessActivity) }
                            .onFailure { notice("系统未提供可用的助手选择入口，请到系统默认应用设置检查。") }
                    }.setNegativeButton("取消", null).show()
            }
            button(this, "系统助手设置 / 恢复原助手") {
                runCatching { SearchAssistantAccess.openSettings(this@SearchAccessActivity) }
                    .onFailure { notice("系统助手设置无法打开。") }
            }
            button(this, "重新检查资格") { refresh() }
        }
        section("快捷方式完整目录", "查看当前资料中的系统快捷方式、应用选择器保存项和手动入口。目录按 40 条分页；显示真实读取数量和截断提示。") {
            button(this, "查看全部快捷方式与诊断") {
                startActivity(Intent(this@SearchAccessActivity, SearchShortcutsActivity::class.java))
            }
        }
        section("Root · 授权诊断", rootMessage) {
            button(this, if (rootBusy) "正在检查…" else "检查 Root（仅诊断）") {
                if (rootBusy) return@button
                AlertDialog.Builder(this@SearchAccessActivity).setTitle("检查 Root 身份？")
                    .setMessage("只执行固定的 su -c id -u，不读取应用私有数据，不修改系统，不代表已经启用 Root 搜索。")
                    .setPositiveButton("检查") { _, _ ->
                        rootBusy = true; render()
                        worker.execute {
                            val result = SearchRootProbe.run()
                            ui.post { if (!isFinishing && !isDestroyed) {
                                rootBusy = false; rootMessage = result; render()
                            } }
                        }
                    }.setNegativeButton("取消", null).show()
            }.isEnabled = !rootBusy
        }
        section("其他增强方式 · 尚未接入",
            "Shizuku / ADB：尚未接入执行后端。\nLauncher：本版不声明 HOME，不替换桌面。\n无障碍兼容：尚未实现逐应用交互适配。\n这些项目不会显示虚假的“已启用”开关。")
    }
    private fun section(title: String, detail: String, actions: (LinearLayout.() -> Unit)? = null) {
        val p = OmniPalette.current(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.glassBackground(this@SearchAccessActivity, p, 18, false)
            addView(TextView(this@SearchAccessActivity).apply { text = title; textSize = 17f; setTextColor(p.text) })
            addView(TextView(this@SearchAccessActivity).apply {
                text = detail; textSize = 13f; setTextColor(p.secondary); setPadding(0, dp(8), 0, dp(6))
            })
            actions?.invoke(this)
        }
        rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    private fun button(parent: LinearLayout, label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 13f
        OmniNativeUi.styleGlassButton(this@SearchAccessActivity, this,
            OmniPalette.current(this@SearchAccessActivity))
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private fun notice(message: String) { AlertDialog.Builder(this).setMessage(message).setPositiveButton("确定", null).show() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun hostLabel(value: String) = when (value) {
        "available" -> "已获得"
        "host_permission_required" -> "未获得（设置助手后仍需重新核验）"
        "unsupported" -> "当前 Android 版本不支持"
        "user_locked" -> "用户资料尚未解锁"
        else -> "系统检查失败：$value"
    }
}
