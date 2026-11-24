package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Switch
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Permission changes are initiated by a visible user action, never by entering this page. */
class SearchAccessActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val dataWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "search-permission-preferences").apply { isDaemon = true }
    }
    private lateinit var root: ScrollView
    private lateinit var rows: LinearLayout
    private lateinit var glass: SearchGlassPageWindow
    private var resumed = false
    private lateinit var monitor: SearchPermissionStateMonitor
    private lateinit var rootSession: SearchRootAuthorizationSession
    private var dataPrefs: SearchUiPreferences? = null
    private var dataBusy = false
    private var dataGeneration = 0L
    private var dataNote = ""
    private var pendingPermission: String? = null
    private var permissionRequestedBefore = false
    private var pendingSettingsPermission: String? = null
    private val permissionHistory by lazy { getSharedPreferences("search_permission_requests", MODE_PRIVATE) }
    private var state: SearchAssistantAccess.State? = null
    private var assistantPending = false
    private var assistantNote = ""
    private val rootBusy get() = rootSession.state.running
    private var verifyAfterManager = false
    private var managerBusy = false
    private var managerGeneration = 0L
    private var managerJob: Future<*>? = null
    private var restoreScroll: Int? = null
    private var focusPermission: String? = null
    private var authorizationRequest = SearchAuthorizationRequest(null)
    private var advancedExpanded = false
    private data class RetainedAccess(val assistantPending: Boolean, val verifyAfterManager: Boolean,
        val rootSession: SearchRootAuthorizationSession, val scroll: Int)
    private var modal: AlertDialog? = null
    companion object { private const val PERMISSION_REQUEST = 3241 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        focusPermission = if (savedInstanceState == null) intent.getStringExtra("focus_permission")
            ?.takeIf { it in setOf("assistant", "root") } else null
        authorizationRequest = SearchAuthorizationRequest(intent.getStringExtra("request_permission"), savedInstanceState != null)
        intent.removeExtra("request_permission")
        advancedExpanded = savedInstanceState?.getBoolean("advancedExpanded") ?: (focusPermission == "root")
        val retained = lastNonConfigurationInstance as? RetainedAccess
        rootSession = retained?.rootSession ?: SearchRootAuthorizationSession()
        pendingPermission = SearchPermissionPolicy.dataKey(savedInstanceState?.getString("permission"))
        permissionRequestedBefore = savedInstanceState?.getBoolean("permission_requested_before", false) ?: false
        pendingSettingsPermission = SearchPermissionPolicy.dataKey(savedInstanceState?.getString("settings_permission"))
        assistantPending = retained?.assistantPending ?: savedInstanceState?.getBoolean("assistantPending", false) ?: false
        // Retain consent only across a configuration change, never replay su after process death.
        verifyAfterManager = retained?.verifyAfterManager ?: false
        monitor = SearchPermissionStateMonitor(this, { latest ->
            state = latest.assistant
            if (assistantPending) assistantPending = false
            assistantNote = latest.error ?: SearchAssistantRecoveryPolicy.describe(latest.assistant).message
            if (resumed) render()
        })
        restoreScroll = retained?.scroll ?: savedInstanceState?.getInt("scroll", 0)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }
        root = ScrollView(this).apply { addView(rows); setBackgroundColor(OmniPalette.current(this@SearchAccessActivity).screen) }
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
        glass = SearchGlassPageWindow(this) { OmniPalette.current(this) }
        glass.attach()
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
        super.onResume(); resumed = true; glass.refresh()
        rootSession.attach { if (resumed) render() }
        monitor.start(); reloadPreferences()
        consumeAuthorizationRequest()
        if (verifyAfterManager) {
            verifyAfterManager = false
            startRootVerification() // Explicitly consented to by "打开管理器并返回复验".
        }
    }
    override fun onPause() {
        resumed = false; dataGeneration++; monitor.stop(); rootSession.detach()
        managerGeneration++; managerJob?.cancel(true); managerJob = null; managerBusy = false
        modal?.dismiss(); modal = null
        glass.detach(); super.onPause()
    }
    override fun onDestroy() {
        dataGeneration++; monitor.close(); managerGeneration++; managerJob?.cancel(true)
        if (!isChangingConfigurations) rootSession.close()
        dataWorker.shutdown(); ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any = RetainedAccess(assistantPending, verifyAfterManager,
        rootSession, root.scrollY)

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("assistantPending", assistantPending)
        outState.putBoolean("rootFlowPending", rootBusy || verifyAfterManager)
        outState.putInt("scroll", root.scrollY)
        outState.putBoolean("advancedExpanded", advancedExpanded)
        pendingPermission?.let { outState.putString("permission", it); outState.putBoolean("permission_requested_before", permissionRequestedBefore) }
        pendingSettingsPermission?.let { outState.putString("settings_permission", it) }
        // Never persist a GRANTED result: the next instance must query the current system state.
        super.onSaveInstanceState(outState)
    }

    private fun beginAssistantRequest() {
        // An older in-flight status read must not consume the new authorization-return marker.
        monitor.stop()
        assistantPending = true; assistantNote = ""
    }

    private fun refresh() {
        if (!resumed) return
        monitor.start(); monitor.refresh(); reloadPreferences()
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

    private fun requestAssistant(reselect: Boolean = false) {
        if (!resumed || assistantPending) return
        beginAssistantRequest()
        render()
        runCatching {
            if (reselect) SearchAssistantAccess.reselect(this) else SearchAssistantAccess.request(this)
        }.onFailure {
            assistantPending = false
            assistantNote = it.message ?: "无法打开系统授权入口"
            monitor.start()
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
        rootSession.start()
    }
    private fun cancelRootVerification() {
        rootSession.cancel()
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

    private fun reloadPreferences() {
        if (!resumed || dataBusy) return
        pendingSettingsPermission?.let { key ->
            pendingSettingsPermission = null
            if (permissionGranted(key)) {
                permissionHistory.edit().remove(key).apply(); updateScope(key, true); return
            }
            dataNote = "尚未授权；可再次打开系统权限设置。"
        }
        val token = ++dataGeneration
        dataWorker.execute {
            val result = runCatching { OmniUiPreferences.read(applicationContext) }
            ui.post {
                if (!resumed || isDestroyed || token != dataGeneration) return@post
                result.onSuccess { dataPrefs = it }.onFailure { dataNote = "搜索范围读取失败，原设置未改变。" }
                render()
            }
        }
    }

    private fun updateScope(key: String, enabled: Boolean) {
        if (dataBusy || isDestroyed || isFinishing) return
        dataBusy = true; render()
        dataWorker.execute {
            val result = runCatching { OmniUiPreferences.update(applicationContext) { p ->
                p.copy(scopes = when (key) {
                    "apps" -> p.scopes.copy(apps = enabled)
                    "contacts" -> p.scopes.copy(contacts = enabled)
                    "calendar" -> p.scopes.copy(calendar = enabled)
                    else -> error("未知搜索范围")
                })
            } }
            ui.post {
                dataBusy = false
                if (isDestroyed || isFinishing) return@post
                result.onSuccess { dataPrefs = it; dataNote = "搜索范围已保存。" }
                    .onFailure { dataNote = "搜索范围保存失败，请重新检查。" }
                if (resumed) { render(); refresh() }
            }
        }
    }

    private fun permissionName(key: String): String = when (key) {
        "contacts" -> Manifest.permission.READ_CONTACTS
        "calendar" -> Manifest.permission.READ_CALENDAR
        else -> error("未知授权类型")
    }
    private fun permissionGranted(key: String) = checkSelfPermission(permissionName(key)) == PackageManager.PERMISSION_GRANTED
    private fun permissionAction(key: String) = SearchPermissionPolicy.action(permissionGranted(key),
        permissionHistory.getBoolean(key, false), shouldShowRequestPermissionRationale(permissionName(key)))

    private fun requestDataPermission(key: String) {
        if (!resumed || dataBusy || pendingPermission != null || pendingSettingsPermission != null) return
        when (permissionAction(key)) {
            SearchPermissionPolicy.Action.ENABLE -> updateScope(key, true)
            SearchPermissionPolicy.Action.REQUEST -> {
                pendingPermission = key
                permissionRequestedBefore = permissionHistory.getBoolean(key, false)
                permissionHistory.edit().putBoolean(key, true).apply()
                runCatching { requestPermissions(arrayOf(permissionName(key)), PERMISSION_REQUEST) }.onFailure {
                    pendingPermission = null; restorePermissionRequestHistory(key)
                    dataNote = "无法打开系统授权请求；可在系统应用信息中为 Search 授权。"; refresh()
                }
            }
            SearchPermissionPolicy.Action.OPEN_SETTINGS -> {
                pendingSettingsPermission = key
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                    .onFailure {
                        pendingSettingsPermission = null
                        dataNote = "系统未提供可用入口，请手动打开设置 → 应用 → Search → 权限。"; refresh()
                    }
            }
        }
    }
    private fun restorePermissionRequestHistory(key: String) {
        val edit = permissionHistory.edit()
        if (permissionRequestedBefore) edit.putBoolean(key, true) else edit.remove(key)
        edit.apply(); permissionRequestedBefore = false
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        val key = pendingPermission ?: return; pendingPermission = null
        if (permissions.size != 1 || grantResults.size != 1 || permissions[0] != permissionName(key) ||
            grantResults[0] !in setOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED)) {
            restorePermissionRequestHistory(key)
            dataNote = "授权请求已取消或中断，可再次点击授权；搜索范围未改变。"; refresh(); return
        }
        permissionRequestedBefore = false
        if (permissionGranted(key)) {
            permissionHistory.edit().remove(key).apply(); updateScope(key, true)
        } else {
            dataNote = if (permissionAction(key) == SearchPermissionPolicy.Action.OPEN_SETTINGS)
                "未授权；再次点击授权可进入系统应用权限设置。" else "未授权；其他搜索功能不受影响。"
            refresh()
        }
    }

    private fun dataPermissions() {
        val prefs = dataPrefs
        section("搜索范围", dataNote.ifEmpty { "系统权限与是否参与搜索分别设置，关闭搜索不会撤销系统权限。" }) {
            if (prefs == null) addView(TextView(this@SearchAccessActivity).apply { text = "正在读取搜索范围…" })
            else toggle(this, "已安装应用与快捷入口", prefs.scopes.apps) { updateScope("apps", it) }
            for ((key, title) in listOf("contacts" to "联系人", "calendar" to "日历")) {
                if (permissionGranted(key)) {
                    if (permissionHistory.contains(key)) permissionHistory.edit().remove(key).apply()
                    if (prefs != null) toggle(this, "$title · 已授权", if (key == "contacts") prefs.scopes.contacts else prefs.scopes.calendar) {
                        if (it) requestDataPermission(key) else updateScope(key, false)
                    }
                } else {
                    val blocked = permissionAction(key) == SearchPermissionPolicy.Action.OPEN_SETTINGS
                    button(this, if (blocked) "前往系统设置授权$title" else "授权$title") { requestDataPermission(key) }
                        .isEnabled = !dataBusy && pendingPermission == null
                }
            }
        }
    }

    private fun toggle(parent: LinearLayout, title: String, value: Boolean, changed: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = title; isChecked = value; minHeight = dp(48); isEnabled = !dataBusy
            setTextColor(OmniPalette.current(this@SearchAccessActivity).text)
            setOnCheckedChangeListener { _, checked -> if (resumed && !dataBusy) changed(checked) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun rootStatusText(): String {
        val status = rootSession.state
        if (status.running) return "正在请求或验证 Root；请在管理器中处理授权，返回后自动显示本次结果。"
        val last = status.last ?: return "未验证。点击后才请求或复验 Root；不会为手机安装 Root。"
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(last.checkedAtMillis))
        return if (last.outcome.status == SearchRootProbe.Status.GRANTED)
            "最近验证通过（$time，uid=0）；可重新验证当前身份。这是最近检查记录，不代表权限永久有效。"
        else "最近检查（$time）：${last.outcome.message()}"
    }

    private fun render() {
        val scroll = restoreScroll ?: root.scrollY
        restoreScroll = null
        rows.removeAllViews()
        section("权限与能力", "授权、身份验证和增强功能分别显示。返回此页会重新检查助手；不会自动申请 Root。") {
            button(this, "返回") { finish() }
        }
        section("普通模式 · 可用", "应用、公开搜索和手动入口不要求 Root 或默认助手。系统快捷方式、联系人和日程各有独立授权条件。")
        dataPermissions()
        val fillStatus = if (MessagingSearchAccessibilityService.isConnected) "服务已连接" else "服务未连接"
        section("QQ、微信搜索填词", "$fillStatus。点选 QQ 或微信搜索后，自动填入本次关键词。可在系统无障碍设置中开启或关闭。") {
            button(this, "打开系统无障碍设置") {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .onFailure { notice("系统无障碍设置无法打开，请从手机设置中进入") }
            }
        }
        val current = state
        val guidance = SearchAssistantRecoveryPolicy.describe(current)
        section("助手权限", buildString {
            append("选择 Search 会替换原默认助手，现有桌面保持不变。\n")
            if (current == null) append("正在检查系统状态…")
            else {
                append(guidance.title).append('\n')
                append("助手角色：")
                append(if (Build.VERSION.SDK_INT < 29) "旧系统按服务判断" else if (current.roleQueryFailed)
                    "查询失败" else if (current.roleHeld) "已选择" else "未选择")
                append("\n系统语音服务匹配：${when {
                    current.voiceQueryFailed -> "查询失败（状态未知）"
                    current.voiceActive -> "已匹配"
                    else -> "未匹配"
                }}")
                append("\n快捷方式资格：${hostLabel(current.hostStatus)}")
            }
            if (assistantNote.isNotEmpty()) append("\n$assistantNote")
            if (current?.needsReselection == true) append("\n\n${guidance.reselectionSteps}")
        }) {
            button(this, when {
                assistantPending -> "等待系统设置返回…"
                current?.needsReselection == true -> "重新选择 Search"
                current?.roleHeld == true || current?.voiceActive == true -> "更改默认助手"
                else -> "获取助手权限"
            }) { requestAssistant(reselect = current?.needsReselection == true) }
                .isEnabled = !assistantPending
            button(this, "系统助手设置 / 恢复原助手") {
                beginAssistantRequest()
                runCatching { SearchAssistantAccess.openSettings(this@SearchAccessActivity) }
                    .onFailure { assistantPending = false; monitor.start(); notice(it.message ?: "系统助手设置无法打开") }
            }.isEnabled = !assistantPending
            button(this, "刷新权限状态") { refresh() }
        }
        if (advancedExpanded) section("高级诊断 · Root", rootStatusText() + "\n当前没有 Root 搜索后端，授权不会增加可用搜索入口。") {
            button(this, if (rootBusy) "正在请求 / 验证…" else if (rootSession.state.last != null) "重新验证 Root" else "获取 / 验证 Root 权限") {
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
        text = label; contentDescription = "$label，权限操作"; textSize = 13f; minHeight = dp(48)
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
