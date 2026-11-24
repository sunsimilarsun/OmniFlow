package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Explicit directory: no keyword gate, no eight-result truncation, no automatic launch. */
class SearchShortcutsActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var previous: Button
    private lateinit var next: Button
    private lateinit var glass: SearchGlassPageWindow
    private var data: SearchShortcutDirectory.Data? = null
    private var page = 0
    private var generation = 0L
    private var pending: Future<*>? = null
    private var signal: CancellationSignal? = null
    private var opening = false
    private var resumed = false
    private var callbackRegistered = false
    private var callbackProblem = false
    private val permissionMonitor by lazy { SearchPermissionStateMonitor(this, ::permissionStateChanged) }
    private var observedAccess: SearchAssistantAccess.State? = null
    private var permissionObservation = 0L
    private var loadPermissionObservation = 0L
    private val changeRefresh = Runnable { if (resumed) reload() }
    private val packageCallback = object : LauncherApps.Callback() {
        private fun changed(user: UserHandle) {
            if (user != Process.myUserHandle()) return
            NativeShortcutSearch.invalidate()
            ui.removeCallbacks(changeRefresh)
            ui.postDelayed(changeRefresh, 250L)
        }
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed(user)
        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(user)
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed(user)
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) = changed(user)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = OmniPalette.current(this)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(palette.screen)
        }
        header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = OmniNativeUi.glassBackground(this@SearchShortcutsActivity, palette, 18, false)
        }
        header.addView(TextView(this).apply {
            text = "全部快捷方式 · 当前资料"; textSize = 18f; setTextColor(palette.text)
        })
        query = EditText(this).apply {
            hint = "搜索应用名、快捷功能或包名"; setSingleLine(true); textSize = 15f
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            OmniNativeUi.styleGlassInput(this@SearchShortcutsActivity, this, palette)
            setTextColor(palette.text); setHintTextColor(palette.secondary)
            setText(savedInstanceState?.getString("query") ?: intent.getStringExtra("query").orEmpty().take(200))
        }
        header.addView(query, LinearLayout.LayoutParams(-1, dp(50)))
        val controls = LinearLayout(this)
        controls.addView(Button(this).apply { text = "权限模式"; setOnClickListener {
            startActivity(Intent(this@SearchShortcutsActivity, SearchAccessActivity::class.java))
        } }, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(Button(this).apply { text = "添加入口"; setOnClickListener {
            startActivity(Intent(this@SearchShortcutsActivity, SearchCatalogActivity::class.java)
                .putExtra("catalog_category", 3))
        } }, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(Button(this).apply { text = "刷新"; setOnClickListener { reload() } }, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(Button(this).apply { text = "复制诊断"; setOnClickListener {
            data?.let { loaded ->
                val report = "Search 系统快捷方式诊断\nAndroid API ${Build.VERSION.SDK_INT}\n" +
                    "助手角色：${loaded.access.roleHeld}；角色查询失败：${loaded.access.roleQueryFailed}\n" +
                    "系统语音服务匹配：${if (loaded.access.voiceQueryFailed) "unknown" else loaded.access.voiceActive.toString()}；实际资格：${loaded.access.hostStatus}\n" +
                    SearchShortcutDiagnostics.systemDetails(loaded.system) +
                    "\n范围：当前用户资料的系统快照；不包含未保存的静态声明或导入候选"
                (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(
                    ClipData.newPlainText("系统快捷方式诊断", report))
                Toast.makeText(this@SearchShortcutsActivity, "已复制系统读取诊断", Toast.LENGTH_SHORT).show()
            }
        } }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(controls)
        status = TextView(this).apply { textSize = 12f; setTextColor(palette.secondary) }
        header.addView(status)
        root.addView(header)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        scroll = ScrollView(this).apply { addView(rows) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val pager = LinearLayout(this).apply {
            background = OmniNativeUi.glassBackground(this@SearchShortcutsActivity, palette, 18, false)
        }
        previous = Button(this).apply { text = "上一页"; setOnClickListener { page--; render(); scroll.scrollTo(0, 0) } }
        next = Button(this).apply { text = "下一页"; setOnClickListener { page++; render(); scroll.scrollTo(0, 0) } }
        pager.addView(previous, LinearLayout.LayoutParams(0, -2, 1f))
        pager.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(pager)
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(dp(12) + bars.left, dp(12) + bars.top, dp(12) + bars.right,
                    dp(12) + maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
        glass = SearchGlassPageWindow(this) { OmniPalette.current(this) }
        glass.attach()
        page = savedInstanceState?.getInt("page") ?: 0
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { page = 0; render() }
            override fun afterTextChanged(s: Editable?) {}
        })
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query.text.toString()); outState.putInt("page", page)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume(); resumed = true; opening = false; glass.refresh()
        try {
            (getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps)?.let {
                it.registerCallback(packageCallback, ui); callbackRegistered = true
            }
        } catch (_: RuntimeException) { callbackProblem = true }
        reload()
        permissionMonitor.start()
    }
    override fun onPause() {
        resumed = false; generation++; signal?.cancel(); pending?.cancel(true)
        permissionMonitor.stop(); observedAccess = null
        ui.removeCallbacks(changeRefresh)
        if (callbackRegistered) {
            runCatching { (getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps)?.unregisterCallback(packageCallback) }
            callbackRegistered = false
        }
        glass.detach(); super.onPause()
    }
    override fun onDestroy() {
        permissionMonitor.close(); worker.shutdownNow(); ui.removeCallbacksAndMessages(null); super.onDestroy()
    }
    private fun reload() {
        if (!resumed) return
        ui.removeCallbacks(changeRefresh)
        loadPermissionObservation = permissionObservation
        opening = false
        signal?.cancel(); pending?.cancel(true)
        val current = ++generation
        val cancellation = CancellationSignal().also { signal = it }
        NativeShortcutSearch.invalidate()
        data = null; rows.removeAllViews(); previous.isEnabled = false; next.isEnabled = false
        status.text = "正在读取公开快捷方式与本机保存入口…"
        pending = worker.submit {
            val result = runCatching { SearchShortcutDirectory.load(applicationContext, cancellation) }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || generation != current) return@post
                result.onSuccess {
                    data = it
                    reconcileInitialPermissionRead()
                    render()
                }.onFailure {
                    status.text = "目录读取失败；原始数据未修改。可重试或打开权限模式检查。"
                }
            }
        }
    }

    private fun permissionStateChanged(latest: SearchPermissionStateMonitor.Snapshot) {
        if (!resumed) return
        val previous = observedAccess
        if (previous == latest.assistant) return // Contacts/calendar do not change this directory.
        observedAccess = latest.assistant
        permissionObservation++
        if (previous != null && (previous.hostStatus != latest.assistant.hostStatus ||
                previous.voiceActive != latest.assistant.voiceActive ||
                previous.voiceQueryFailed != latest.assistant.voiceQueryFailed)) {
            queuePermissionRefresh()
        } else if (previous == null) reconcileInitialPermissionRead()
        // Role-only changes affect the diagnostic label, not the shortcut query itself.
        data = data?.copy(access = latest.assistant)
        if (data != null) render()
    }

    private fun reconcileInitialPermissionRead() {
        if (permissionObservation <= loadPermissionObservation) return
        val observed = observedAccess ?: return
        val loaded = data ?: return
        val actualHost = when (observed.hostStatus) {
            "available" -> "granted"
            "host_permission_required" -> "denied"
            else -> null
        }
        val loadedHost = loaded.system.diagnostics.hostPermission.takeIf { it in setOf("granted", "denied") }
        val voice = loaded.system.diagnostics.activeAssistant
        if ((actualHost != null && loadedHost != null && actualHost != loadedHost) ||
            (!observed.voiceQueryFailed && voice != null && voice != observed.voiceActive)) queuePermissionRefresh()
    }

    private fun queuePermissionRefresh() {
        if (!resumed) return
        loadPermissionObservation = permissionObservation
        // Revoke old rows immediately; coalesce observer, service-ready and shortcut callbacks.
        data = null; rows.removeAllViews(); previous.isEnabled = false; next.isEnabled = false
        opening = false
        signal?.cancel(); pending?.cancel(true); generation++
        status.text = "读取资格已变化，正在更新快捷方式…"
        ui.removeCallbacks(changeRefresh)
        ui.postDelayed(changeRefresh, 100L)
    }
    private fun render() {
        if (!::rows.isInitialized) return
        val loaded = data ?: return
        val filtered = loaded.rows.filter { SearchAccessPolicy.matches(query.text.toString(), it.fields) }
        val window = SearchAccessPolicy.page(filtered, page)
        page = window.page
        status.text = buildString {
            append(SearchShortcutDiagnostics.systemSummary(loaded.system)).append('\n')
            append("系统状态：${loaded.system.status}；读取资格：${loaded.system.diagnostics.hostPermission}\n")
            append("助手角色：${if (loaded.access.roleQueryFailed) "查询失败" else if (loaded.access.roleHeld) "已选择" else "未选择"}；")
            append("系统语音服务匹配：${loaded.system.diagnostics.activeAssistant?.let { if (it) "是" else "否" } ?: "未知"}\n")
            append(SearchShortcutDiagnostics.systemResponse(loaded.system)).append('\n')
            append("系统快捷方式清单 ${loaded.systemBookmarks?.size ?: "读取失败"}，")
            append("静态声明保存 ${loaded.staticCount}，应用选择器保存 ${loaded.pickedCount}，手动/目录入口 ${loaded.configuredCount}；")
            append("创建器 ${loaded.creatorCount?.toString() ?: "未知"}（不是快捷方式总数）\n")
            append("匹配 ${window.total}，显示 ${window.from}–${window.to}；第 ${window.page + 1}/${window.pages} 页\n")
            append("此目录 40 条/页；仅当前资料的系统快照与已保存入口。未保存的静态声明与导入候选请在应用快捷入口中查看。")
            if (loaded.system.truncated) append("\n系统有效项超过 ${SearchAccessPolicy.MAX_SNAPSHOT}，本次目录仍有截断；不是全量扫描。")
            loaded.system.fallbackReason?.let { append("\n$it") }
            loaded.warnings.forEach { append("\n$it") }
            if (callbackProblem) append("\n系统变更监听不可用，请手动刷新。")
            if (loaded.system.status == "host_permission_required")
                append("\n已选择助手不等于系统已授予读取资格；可在权限模式核对服务与资格。其他保存入口仍可用。")
        }
        rows.removeAllViews()
        val palette = OmniPalette.current(this)
        window.items.forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(68); setPadding(dp(14), dp(12), dp(14), dp(12))
                background = OmniNativeUi.glassBackground(this@SearchShortcutsActivity, palette, 18, false)
                addView(TextView(this@SearchShortcutsActivity).apply { text = row.title; textSize = 15f; setTextColor(palette.text) })
                addView(TextView(this@SearchShortcutsActivity).apply {
                    text = "${row.appName} · ${row.source}"; textSize = 12f; setTextColor(palette.secondary)
                })
                contentDescription = "${row.title}，${row.appName}，${row.source}，点击打开"
                setOnClickListener { open(row) }
                val system = row.systemRef
                if (system != null && loaded.systemBookmarks != null) {
                    val saved = loaded.systemBookmarks.firstOrNull { it.key == system.key }
                    addView(Button(this@SearchShortcutsActivity).apply {
                        text = when (saved) { system -> "从清单移除"; null -> "添加到清单"; else -> "更新清单名称" }
                        setOnClickListener { changeSystemBookmark(system, remove = saved == system) }
                    })
                }
                if (row.staticRef != null) addView(Button(this@SearchShortcutsActivity).apply {
                    text = "移除保存入口"
                    contentDescription = "移除 ${row.title}，不影响目标应用"
                    setOnClickListener { removeStatic(row.staticRef) }
                })
            }
            rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
        if (window.total == 0) rows.addView(TextView(this).apply {
            text = "没有匹配的已载入入口；请检查上方权限状态、来源数量或清空关键词。"
            setTextColor(palette.text); setPadding(dp(12), dp(16), dp(12), dp(16))
        })
        previous.isEnabled = page > 0
        next.isEnabled = page + 1 < window.pages
    }
    private fun open(row: SearchShortcutDirectory.Row) {
        if (opening || !resumed) return
        opening = true
        val epoch = generation
        val saved = row.systemRef
        if (row.item.kind == "shortcut" && saved != null && data?.systemBookmarks?.contains(saved) == true) {
            NativeSystemShortcutStore.openAsync(this, saved, { resumed && epoch == generation }) { result ->
                opening = false
                if (resumed && epoch == generation) result.onSuccess { finish() }.onFailure {
                    Toast.makeText(this, it.message ?: "系统快捷方式已不可用", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        worker.execute {
            val allowed = runCatching { OmniUiPreferences.read(applicationContext).scopes.apps }
            ui.post {
                if (!resumed || isDestroyed || isFinishing || epoch != generation) return@post
                if (allowed.getOrDefault(false)) {
                    NativeStaticShortcutStore.openAsync(this, row.item, { resumed && generation == epoch }) { result ->
                        if (!resumed || generation != epoch || isDestroyed || isFinishing) return@openAsync
                        opening = false
                        result.onSuccess { finish() }.onFailure {
                            Toast.makeText(this, it.message ?: "该入口已失效，请刷新后重试", Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    opening = false
                    Toast.makeText(this, "本机应用搜索已关闭或配置无法读取；未执行入口", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    private fun changeSystemBookmark(ref: NativeSystemShortcutStore.Ref, remove: Boolean) {
        if (!resumed || opening) return
        opening = true
        worker.execute {
            val result = runCatching {
                if (remove) NativeSystemShortcutStore.remove(applicationContext, ref)
                else NativeSystemShortcutStore.save(applicationContext, ref)
            }
            ui.post {
                opening = false
                if (!resumed || isFinishing || isDestroyed) return@post
                result.onSuccess { Toast.makeText(this, if (remove) "已从清单移除" else "已添加到清单", Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(this, it.message ?: "清单更新失败", Toast.LENGTH_LONG).show() }
                reload()
            }
        }
    }

    private fun removeStatic(ref: StaticShortcutPolicy.Ref) {
        if (!resumed || opening) return
        AlertDialog.Builder(this).setTitle("移除 ${ref.label}？")
            .setMessage("仅移除 Search 保存的静态入口，不修改目标应用。可从添加目录重新试运行。")
            .setPositiveButton("移除") { _, _ ->
                opening = true
                worker.execute {
                    val result = runCatching { NativeStaticShortcutStore.remove(applicationContext, ref) }
                    ui.post {
                        opening = false
                        if (isDestroyed || isFinishing) return@post
                        result.onSuccess { reload() }.onFailure {
                            Toast.makeText(this, it.message ?: "移除失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.setNegativeButton("取消", null).show()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
