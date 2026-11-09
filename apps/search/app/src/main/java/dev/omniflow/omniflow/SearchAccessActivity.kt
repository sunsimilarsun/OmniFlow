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
import java.util.concurrent.Future

/** Permission changes are initiated by a visible user action, never by entering this page. */
class SearchAccessActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val rootWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "search-root-authorization").apply { isDaemon = true }
    }
    private lateinit var root: ScrollView
    private lateinit var rows: LinearLayout
    private lateinit var glass: SearchComponentGlass
    private var generation = 0L
    private var resumed = false
    private var checking = false
    private var statusJob: Future<*>? = null
    private var state: SearchAssistantAccess.State? = null
    private var assistantPending = false
    private var assistantNote = ""
    private var rootBusy = false
    private var rootEpoch = 0L
    private var rootJob: Future<*>? = null
    private var rootMessage = "未验证。仅在你点击后请求或复验 Root，不会为手机安装 Root。"
    private var verifyAfterManager = false
    private var managerBusy = false
    private var managerGeneration = 0L
    private var managerJob: Future<*>? = null
    private var restoreScroll: Int? = null
    private var focusPermission: String? = null
    private var authorizationRequest = SearchAuthorizationRequest(null)
    private var advancedExpanded = false
    private data class RetainedAccess(val assistantPending: Boolean, val verifyAfterManager: Boolean,
        val rootMessage: String, val scroll: Int)
    private var modal: AlertDialog? = null
    private val delayedRefresh = Runnable { if (resumed) refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        focusPermission = if (savedInstanceState == null) intent.getStringExtra("focus_permission")
            ?.takeIf { it in setOf("assistant", "root") } else null
        authorizationRequest = SearchAuthorizationRequest(intent.getStringExtra("request_permission"), savedInstanceState != null)
        intent.removeExtra("request_permission")
        advancedExpanded = savedInstanceState?.getBoolean("advancedExpanded") ?: (focusPermission == "root")
        val retained = lastNonConfigurationInstance as? RetainedAccess
        assistantPending = retained?.assistantPending ?: savedInstanceState?.getBoolean("assistantPending", false) ?: false
        // Retain consent only across a configuration change, never replay su after process death.
        verifyAfterManager = retained?.verifyAfterManager ?: false
        rootMessage = retained?.rootMessage ?: if (savedInstanceState?.getBoolean("rootFlowPending", false) == true)
            "上次 Root 授权流程已中断，请点击获取 / 验证 Root 权限继续；未自动重新申请。"
            else "未验证。仅在你点击后请求或复验 Root，不会为手机安装 Root。"
        restoreScroll = retained?.scroll ?: savedInstanceState?.getInt("scroll", 0)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }
        root = ScrollView(this).apply { addView(rows); setBackgroundColor(Color.TRANSPARENT) }
        setContentView(root)
        // API 30+ PhoneWindow needs its decor installed before obtaining the insets controller.
        OmniNativeUi.applySystemBarContrast(window, OmniPalette.current(this).dark)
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
    override fun onNewIntent(incoming: Intent) {
        super.onNewIntent(incoming); setIntent(incoming)
        focusPermission = incoming.getStringExtra("focus_permission")?.takeIf { it in setOf("assistant", "root") }
        authorizationRequest = SearchAuthorizationRequest(incoming.getStringExtra("request_permission"))
        incoming.removeExtra("request_permission")
        if (focusPermission == "root") advancedExpanded = true
        render()
        if (resumed) consumeAuthorizationRequest()
    }
    override fun onResume() {
        super.onResume(); resumed = true; glass.start(); refresh()
        consumeAuthorizationRequest()
        if (verifyAfterManager) {
            verifyAfterManager = false
            startRootVerification() // Explicitly consented to by "打开管理器并返回复验".
        }
    }
    override fun onPause() {
        resumed = false; generation++; statusJob?.cancel(true); checking = false
        managerGeneration++; managerJob?.cancel(true); managerJob = null; managerBusy = false
        ui.removeCallbacks(delayedRefresh); modal?.dismiss(); modal = null
        glass.stop(); super.onPause()
    }
    override fun onDestroy() {
        generation++; rootEpoch++; statusJob?.cancel(true); rootJob?.cancel(true); managerGeneration++; managerJob?.cancel(true)
        rootWorker.shutdownNow(); ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any = RetainedAccess(assistantPending, verifyAfterManager,
        if (rootBusy) "配置变化已结束本次 Root 检查，请明确点击重新验证；没有自动重试。" else rootMessage, root.scrollY)

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("assistantPending", assistantPending)
        outState.putBoolean("rootFlowPending", rootBusy || verifyAfterManager)
        outState.putInt("scroll", root.scrollY)
        outState.putBoolean("advancedExpanded", advancedExpanded)
        // Never persist a GRANTED result: the next instance must query the current system state.
        super.onSaveInstanceState(outState)
    }

    private fun beginAssistantRequest() {
        // An older in-flight status read must not consume the new authorization-return marker.
        generation++; statusJob?.cancel(true); statusJob = null; checking = false
        ui.removeCallbacks(delayedRefresh)
        assistantPending = true; assistantNote = ""
    }

    private fun refresh() {
        if (!resumed || checking) return
        checking = true
        val epoch = ++generation
        NativeShortcutSearch.invalidate()
        statusJob = SearchAsyncWorker.submit {
            val result = runCatching { SearchAssistantAccess.inspect(applicationContext) }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || epoch != generation) return@post
                checking = false
                result.onSuccess {
                    state = it
                    val returned = assistantPending
                    if (returned || assistantNote.isNotEmpty()) {
                        assistantPending = false
                        assistantNote = when {
                            it.voiceActive && it.hostGranted -> "返回核验完成，助手服务与快捷方式访问均已获得。"
                            it.roleHeld || it.voiceActive -> "已选择助手，但快捷方式资格尚未确认；可稍后重新检查。"
                            else -> "未检测到有效授权；可能取消了选择或系统未接受。普通搜索不受影响。"
                        }
                        if (returned) {
                            ui.removeCallbacks(delayedRefresh)
                            ui.postDelayed(delayedRefresh, 700L)
                        }
                    }
                }.onFailure { state = null; assistantPending = false; assistantNote = "系统检查失败，请重新检查或进入系统设置。" }
                render()
            }
        }
        if (statusJob == null) { checking = false; assistantPending = false; assistantNote = "查询任务繁忙，请重试。"; render() }
    }

    @Deprecated("Activity result API for standalone minSdk24 app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SearchAssistantAccess.REQUEST_ROLE) {
            // RESULT_OK is not used as proof of shortcut access; onResume does the real checks.
            assistantPending = true
            if (resumed) refresh()
        }
    }

    private fun requestAssistant() {
        if (!resumed || assistantPending) return
        beginAssistantRequest()
        runCatching { SearchAssistantAccess.request(this) }.onFailure {
            assistantPending = false
            assistantNote = it.message ?: "无法打开系统授权入口"
            render()
        }
    }

    private fun consumeAuthorizationRequest() {
        // This action comes only from an explicit in-app button. Clear before any side effect.
        when (authorizationRequest.consume()) {
            "assistant" -> requestAssistant()
            "root" -> { advancedExpanded = true; startRootVerification() }
        }
    }

    private fun startRootVerification() {
        if (!resumed || rootBusy || isFinishing || isDestroyed) return
        rootBusy = true
        val epoch = ++rootEpoch
        rootMessage = "正在请求或验证 Root；若没有弹窗，请在管理器的超级用户页面允许 Search。"
        render()
        rootJob = rootWorker.submit {
            val outcome = SearchRootProbe.verify()
            ui.post {
                if (isFinishing || isDestroyed || epoch != rootEpoch) return@post
                rootBusy = false; rootJob = null
                rootMessage = "最近一次检查：" + outcome.message() + "\n该结果不代表权限永久有效。"
                if (resumed) render()
            }
        }
    }
    private fun cancelRootVerification() {
        rootEpoch++; rootJob?.cancel(true); rootJob = null; rootBusy = false
        rootMessage = "本次检查已取消；需要撤销已有授权时，请在 Root 管理器中操作。"
        render()
    }

    private fun openRootManager() {
        if (!resumed || rootBusy || managerBusy) return
        managerBusy = true; render()
        val epoch = ++managerGeneration
        val job = SearchAsyncWorker.submit {
            val managers = listOf("Magisk" to "com.topjohnwu.magisk",
                "KernelSU" to "me.weishu.kernelsu", "APatch" to "me.bmax.apatch")
                .mapNotNull { (name, pkg) ->
                    runCatching { packageManager.getLaunchIntentForPackage(pkg) }
                        .getOrNull()?.let { Triple(name, pkg, it) }
                }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || epoch != managerGeneration) return@post
                managerBusy = false; managerJob = null; render()
                if (managers.isEmpty()) {
                    notice("未发现可直接打开的管理器。请手动打开你的 Root 管理器，在超级用户列表中找到 $packageName 并允许，返回后点击“获取 / 验证 Root 权限”。旧版隐藏管理器可能无法自动发现。")
                } else {
                    showDialog(AlertDialog.Builder(this).setTitle("打开管理器并返回复验")
                        .setItems(managers.map { it.first }.toTypedArray()) { _, index ->
                            val chosen = managers[index]
                            verifyAfterManager = true
                            runCatching { startActivity(chosen.third.setPackage(chosen.second)) }
                                .onFailure { verifyAfterManager = false; notice("所选管理器无法打开，请手动授权后重试。") }
                        }.setNegativeButton("取消", null).create())
                }
            }
        }
        managerJob = job
        if (job == null) { managerBusy = false; render(); notice("当前任务繁忙，请重试。") }
    }

    private fun render() {
        val scroll = restoreScroll ?: root.scrollY
        restoreScroll = null
        rows.removeAllViews()
        section("权限与能力", "授权、身份验证和增强功能分别显示。返回此页会重新检查助手；不会自动申请 Root。") {
            button(this, "返回") { finish() }
        }
        section("普通模式 · 可用", "应用、公开搜索和手动入口不要求 Root 或默认助手。系统快捷方式、联系人和日程各有独立授权条件。")
        val current = state
        section("助手权限", buildString {
            append("选择 Search 会替换原默认助手，现有桌面保持不变。\n")
            if (current == null) append(if (checking) "正在检查系统状态…" else "状态未确认")
            else {
                append("助手角色：")
                append(if (Build.VERSION.SDK_INT < 29) "旧系统按服务判断" else if (current.roleQueryFailed)
                    "查询失败" else if (current.roleHeld) "已选择" else "未选择")
                append("\n交互服务：${if (current.voiceActive) "已激活" else "未激活"}")
                append("\n快捷方式资格：${hostLabel(current.hostStatus)}")
            }
            if (assistantNote.isNotEmpty()) append("\n$assistantNote")
        }) {
            button(this, if (assistantPending) "等待系统授权返回…" else "获取助手权限") { requestAssistant() }
                .isEnabled = !assistantPending
            button(this, "系统助手设置 / 恢复原助手") {
                beginAssistantRequest()
                runCatching { SearchAssistantAccess.openSettings(this@SearchAccessActivity) }
                    .onFailure { assistantPending = false; notice(it.message ?: "系统助手设置无法打开") }
            }.isEnabled = !assistantPending
            button(this, if (checking) "正在检查…" else "重新检查助手资格") { refresh() }.isEnabled = !checking
        }
        if (advancedExpanded) section("高级诊断 · Root", rootMessage + "\n仅执行固定身份验证命令，不读取私有数据、不修改系统。部分管理器版本需先在超级用户页手动允许。当前没有 Root 搜索后端，授权不会增加可用搜索入口。") {
            button(this, if (rootBusy) "正在请求 / 验证…" else "获取 / 验证 Root 权限") {
                startRootVerification()
            }.isEnabled = !rootBusy
            if (rootBusy) button(this, "取消本次检查") { cancelRootVerification() }
            button(this, if (managerBusy) "正在查找 Root 管理器…" else "打开 Root 管理器并返回复验") { openRootManager() }
                .isEnabled = !rootBusy && !managerBusy
        } else section("高级诊断", "可手动检查 Root 身份；当前不用于搜索，也不增加可发现的入口。") {
            button(this, "查看高级诊断") { advancedExpanded = true; focusPermission = "root"; render() }
        }
        section("快捷方式", "添加到清单仍是本机引用；“固定到 Search”会单独申请系统固定。已固定的同一入口由 Android 在每次启动时核验。") {
            button(this, "查看全部快捷方式与诊断") {
                startActivity(Intent(this@SearchAccessActivity, SearchShortcutsActivity::class.java))
            }
        }
        section("尚未接入的增强能力", "Shizuku / ADB 执行、屏幕无障碍提取、OCR 尚未交付；本版不声明 HOME，不替换桌面。不会显示假的启用状态。")
        val focus = focusPermission
        root.post {
            if (!isFinishing && !isDestroyed) {
                val target = (0 until rows.childCount).map(rows::getChildAt).firstOrNull { it.tag == focus && focus != null }
                root.scrollTo(0, target?.top ?: scroll)
                if (target != null) {
                    target.announceForAccessibility(if (focus == "root") "Root 权限，点击按钮后申请或打开管理器" else "助手权限，点击按钮后进入系统选择")
                    focusPermission = null
                }
            }
        }
    }
    private fun showDialog(dialog: AlertDialog) { modal?.dismiss(); modal = dialog; dialog.show() }
    private fun section(title: String, detail: String, actions: (LinearLayout.() -> Unit)? = null) {
        val p = OmniPalette.current(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = when (title) { "助手权限" -> "assistant"; "高级诊断 · Root" -> "root"; else -> null }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.glassBackground(this@SearchAccessActivity, p, 18, false)
            addView(TextView(this@SearchAccessActivity).apply { text = title; textSize = 17f; setTextColor(p.text) })
            addView(TextView(this@SearchAccessActivity).apply {
                text = detail; textSize = 13f; setTextColor(p.secondary); setPadding(0, dp(8), 0, dp(6))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            actions?.invoke(this)
        }
        rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    private fun button(parent: LinearLayout, label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 13f; minHeight = dp(48)
        OmniNativeUi.styleGlassButton(this@SearchAccessActivity, this, OmniPalette.current(this@SearchAccessActivity))
        setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private fun notice(message: String) { showDialog(AlertDialog.Builder(this).setMessage(message).setPositiveButton("确定", null).create()) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun hostLabel(value: String) = when (value) {
        "available" -> "已获得"
        "host_permission_required" -> "未获得（角色选择不等于资格已授予）"
        "unsupported" -> "此 Android 版本不支持"
        "user_locked" -> "用户资料尚未解锁"
        else -> "系统检查失败：$value"
    }
}
