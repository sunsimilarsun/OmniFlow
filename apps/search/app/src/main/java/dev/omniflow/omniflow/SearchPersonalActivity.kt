package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.view.WindowInsets
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Local history, app overrides and explicit pin management; no independently executable routes. */
class SearchPersonalActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private lateinit var filter: EditText
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private var page = "history"
    private var pageIndex = 0
    private var epoch = 0L
    private var resumed = false
    private var busy = false
    private var opening = false
    private var error: String? = null
    private var history = SearchHistoryStore.Snapshot()
    private var apps = emptyMap<String, SearchPersonalPolicy.AppChoice>()
    private data class AppDirectory(val choices: Map<String, SearchPersonalPolicy.AppChoice>, val labels: Map<String, String>)
    private var appLabels = emptyMap<String, String>()
    private val icons by lazy { SearchButtonIconBinder(this) }
    private var shortcuts = emptyList<NativeSystemShortcutStore.Ref>()
    private var pins = emptyMap<String, SearchPinnedShortcuts.Receipt>()
    private var pinAudit: NativeSystemShortcutStore.Audit? = null
    private var expected: SearchPersonalPolicy.AppChoice? = null
    private var draft: SearchPersonalPolicy.AppChoice? = null
    private var aliasInput: EditText? = null
    private var pinnedInput: CheckBox? = null
    private var hiddenInput: CheckBox? = null
    private var hideShortcutsInput: CheckBox? = null
    private var modal: AlertDialog? = null
    private var platformBack: Any? = null
    private var initialApp: Pair<String, String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = OmniPalette.current(this)
        OmniNativeUi.applySystemBarContrast(window, p.dark)
        page = (savedInstanceState?.getString("page") ?: intent.getStringExtra("page"))
            ?.takeIf { it in setOf("history", "apps", "pins", "edit", "audit") } ?: "history"
        pageIndex = savedInstanceState?.getInt("pageIndex", 0) ?: 0
        if (savedInstanceState != null) {
            val pendingPackage = savedInstanceState.getString("initial_package")
            val pendingLabel = savedInstanceState.getString("initial_label")
            if (pendingPackage != null && pendingLabel != null) initialApp = pendingPackage to pendingLabel
            runCatching {
                expected = savedInstanceState.getString("expected")?.let { SearchAppChoices.decode(JSONObject(it)) }
                draft = savedInstanceState.getString("draft")?.let { SearchAppChoices.decode(JSONObject(it)) }
            }.onFailure { page = "apps"; expected = null; draft = null }
        } else {
            val pkg = intent.getStringExtra("app_package")
            val label = intent.getStringExtra("app_label")
            if (pkg != null && label != null) initialApp = pkg to label
        }
        if (page == "edit" && draft == null) page = "apps"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        root.addView(label("个人搜索与入口管理", 20f))
        val nav = LinearLayout(this)
        listOf("history" to "历史", "apps" to "应用偏好", "pins" to "固定管理").forEach { (id, text) ->
            val button = button(text) { navigate(id) }
            nav.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        filter = EditText(this).apply {
            hint = "筛选名称、关键词或包名"; setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(160))
            OmniNativeUi.styleGlassInput(this@SearchPersonalActivity, this, p)
            setText(savedInstanceState?.getString("filter").orEmpty())
        }
        root.addView(filter)
        status = label("", 13f); status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        root.addView(status)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(button("返回") { requestBack() })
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
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { requestBack() }
            platformBack = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (page != "edit") { pageIndex = 0; render() }
            }
        })
        render()
    }
    override fun onResume() { super.onResume(); resumed = true; opening = false; reload() }
    override fun onPause() {
        captureDraft(); resumed = false; epoch++; modal?.dismiss(); modal = null
        icons.cancel()
        super.onPause()
    }
    override fun onDestroy() {
        epoch++; ui.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= 33) (platformBack as? android.window.OnBackInvokedCallback)?.let {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
        }
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        captureDraft()
        outState.putString("initial_package", initialApp?.first)
        outState.putString("initial_label", initialApp?.second)
        outState.putString("page", page); outState.putInt("pageIndex", pageIndex)
        outState.putString("filter", filter.text.toString())
        outState.putString("expected", expected?.let { SearchAppChoices.encode(it).toString() })
        outState.putString("draft", draft?.let { SearchAppChoices.encode(it).toString() })
        super.onSaveInstanceState(outState)
    }
    // Android 13+ uses the registered OnBackInvokedCallback above. Android 7–12 still
    // deliver Activity.onBackPressed; both paths share the unsaved-draft checks.
    // Keep only this legacy bridge suppressed, never the Activity or the lint task.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("API 24–32 back compatibility; API 33+ uses OnBackInvokedCallback")
    override fun onBackPressed() { requestBack() }
    private fun requestBack() {
        if (page == "edit") navigate("apps") else if (page == "audit") navigate("pins") else finish()
    }
    private fun navigate(target: String) {
        if (busy || opening) { status.text = "正在处理，请勿重复提交。"; return }
        captureDraft()
        fun go() {
            page = target; pageIndex = 0; error = null; draft = null; expected = null
            aliasInput = null; pinnedInput = null; hiddenInput = null; hideShortcutsInput = null
            filter.setText(""); reload()
        }
        val editing = draft
        val unchanged = editing == expected || (expected == null && editing != null &&
            editing.alias.isBlank() && !editing.pinned && !editing.hidden && !editing.hideShortcuts)
        if (page == "edit" && !unchanged) confirm("放弃未保存修改？", "只关闭编辑，不修改已经保存的应用偏好。", ::go)
        else go()
    }
    private fun reload() {
        if (!resumed) return
        captureDraft()
        val token = ++epoch
        busy = true; error = null; render()
        val selected = page
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                when (selected) {
                    "history" -> SearchHistoryStore.load(applicationContext)
                    "apps", "edit" -> {
                        val choices = SearchAppChoices.load(applicationContext)
                        SearchIconOverrides.read(applicationContext)
                        @Suppress("DEPRECATION")
                        val visible = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                            .mapNotNull { result ->
                                val info = result.activityInfo ?: return@mapNotNull null
                                if (!info.enabled || info.applicationInfo?.enabled != true) return@mapNotNull null
                                info.packageName to result.loadLabel(packageManager).toString().ifBlank { info.packageName }
                            }.distinctBy { it.first }.toMap()
                        AppDirectory(choices, visible)
                    }
                    "audit" -> NativeSystemShortcutStore.audit(applicationContext)
                    else -> {
                        SearchIconOverrides.read(applicationContext)
                        NativeSystemShortcutStore.load(applicationContext) to NativeSystemShortcutStore.receipts(applicationContext)
                    }
                }
            }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false
                result.onSuccess { value ->
                    @Suppress("UNCHECKED_CAST")
                    when (selected) {
                        "history" -> history = value as SearchHistoryStore.Snapshot
                        "apps", "edit" -> {
                            val directory = value as AppDirectory
                            apps = directory.choices; appLabels = directory.labels
                        }
                        "audit" -> pinAudit = value as NativeSystemShortcutStore.Audit
                        else -> {
                            val pair = value as Pair<List<NativeSystemShortcutStore.Ref>, Map<String, SearchPinnedShortcuts.Receipt>>
                            shortcuts = pair.first; pins = pair.second
                        }
                    }
                    initialApp?.let { (pkg, text) ->
                        initialApp = null
                        runCatching {
                            val entry = apps[pkg] ?: SearchPersonalPolicy.AppChoice(pkg, text)
                            SearchPersonalPolicy.validate(entry)
                            page = "apps"
                            SearchSettingsNavigation.editAppAppearance(this, pkg, entry.label)
                        }.onFailure { error = it.message ?: "应用偏好无效" }
                    }
                }.onFailure { error = "读取失败，原数据未覆盖：${it.message ?: it.javaClass.simpleName}" }
                render()
            }
        }
        if (job == null) { busy = false; error = "后台任务繁忙，请重新进入页面"; render() }
    }
    private fun mutate(success: String, work: () -> Unit, after: () -> Unit = {}) {
        if (busy || !resumed) return
        captureDraft()
        val token = ++epoch
        busy = true; error = null; render()
        val job = SearchAsyncWorker.submit {
            val result = runCatching(work)
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false
                result.onSuccess {
                    after(); Toast.makeText(this, success, Toast.LENGTH_LONG).show(); reload()
                }.onFailure { error = it.message ?: "操作未确认，请刷新核对"; render() }
            }
        }
        if (job == null) { busy = false; error = "后台任务繁忙，未提交操作"; render() }
    }
    private fun render() {
        if (!this::body.isInitialized) return
        icons.cancel()
        filter.visibility = if (page == "edit") View.GONE else View.VISIBLE
        status.text = error ?: if (busy) "正在处理…" else when (page) {
            "history" -> "历史默认关闭；仅记录明确提交/选择的关键词，不记录逐字输入。常见敏感格式会过滤，但不能保证识别所有隐私。"
            "apps" -> "搜索全部可见应用，在这里编辑别名、置顶、隐藏和图标。已隐藏应用仍可在此恢复；系统停用或已卸载项仅保留已有偏好。"
            "pins" -> "系统固定与添加清单是两步。固定到 Search 不会添加桌面图标；撤销助手后的启动最终由 Android 判断。"
            "audit" -> "只核对当前用户资料中由 Search 固定的入口；修复不会新建系统固定或恢复任何权限。"
            else -> "修改保存后生效；离开前会提示未保存的更改。"
        }
        body.removeAllViews()
        if (page == "edit") { renderEditor(); return }
        if (busy || error != null) {
            if (!busy) {
                body.addView(button("重新读取") { reload() })
                if (page == "audit") body.addView(button("打开权限与能力") {
                    startActivity(Intent(this, SearchAccessActivity::class.java))
                })
            }
            return
        }
        val needle = SearchPersonalPolicy.fold(filter.text.toString())
        when (page) {
            "history" -> renderHistory(needle)
            "apps" -> renderApps(needle)
            "audit" -> renderPinAudit(needle)
            else -> renderPins(needle)
        }
    }
    private fun renderHistory(needle: String) {
        body.addView(button(if (history.enabled) "关闭历史并清空" else "启用本机搜索历史") {
            val enable = !history.enabled
            confirm(if (enable) "启用历史？" else "关闭并清空历史？",
                if (enable) "仅保存在 Search 私有空间，最多100条/30天，在访问时清理过期项。联系人/日程点击、URL与常见敏感格式不记录。"
                else "清空已保存记录并停止记录；之后重新启用也不会恢复。") {
                mutate(if (enable) "已启用历史" else "已关闭并清空", {
                    SearchHistoryStore.setEnabled(applicationContext, enable)
                })
            }
        })
        if (history.rows.isNotEmpty()) body.addView(button("清空全部历史") {
            confirm("清空历史？", "此操作不改变历史开关，也不会删除搜索来源。") {
                mutate("已清空", { SearchHistoryStore.clear(applicationContext) })
            }
        })
        val rows = history.rows.filter { needle in SearchPersonalPolicy.fold(it.query) }
        if (rows.isEmpty()) body.addView(label(if (history.enabled) "暂无匹配的历史" else "历史未开启", 14f))
        pageRows(rows, 20).forEach { row ->
            card(row.query, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.usedAt))) {
                addView(button("填入搜索框，不自动搜索") {
                    if (callingActivity != null) {
                        setResult(RESULT_OK, Intent().putExtra("query", row.query))
                    } else {
                        // Only this explicit history action fills Search. It never submits externally.
                        startActivity(Intent(this@SearchPersonalActivity, SearchMainActivity::class.java)
                            .setAction(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                            .putExtra(Intent.EXTRA_PROCESS_TEXT, row.query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    finish()
                })
                addView(button("删除此条") { mutate("已删除", { SearchHistoryStore.remove(applicationContext, row) }) })
            }
        }
        paging(rows.size, 20)
    }
    private fun renderApps(needle: String) {
        val all = appLabels.mapValues { (pkg, text) -> apps[pkg]?.copy(label = text) ?: SearchPersonalPolicy.AppChoice(pkg, text) } +
            apps.filterKeys { it !in appLabels }
        val rows = all.values.filter { needle in SearchPersonalPolicy.fold("${it.label} ${it.packageName} ${it.alias}") }
            .sortedWith(compareByDescending<SearchPersonalPolicy.AppChoice> { it.pinned }.thenBy { it.label }.thenBy { it.packageName })
        if (rows.isEmpty()) body.addView(label("没有匹配的可见应用或已保存偏好。", 14f))
        pageRows(rows, 40).forEach { entry ->
            card(entry.label, entry.packageName + "\n别名：${entry.alias.ifBlank { "无" }} · ${if (entry.hideShortcuts) "应用及搜索快捷入口已隐藏" else if (entry.hidden) "应用已隐藏" else if (entry.pinned) "已置顶" else "正常"}") {
                val image = ImageView(this@SearchPersonalActivity).apply { contentDescription = "${entry.label} 图标" }
                addView(image, LinearLayout.LayoutParams(dp(40), dp(40)))
                val appKey = "app:${entry.packageName}"
                icons.imageTarget(image, NativeLocalSearch.Item("app", entry.label, "应用", packageName = entry.packageName),
                    OmniUiPreferences.peek(), SearchIconOverrides.peek(applicationContext, appKey)?.let { mapOf(appKey to it) }.orEmpty(),
                    OmniPalette.current(this@SearchPersonalActivity).text, 36)
                if (entry.packageName !in appLabels) addView(label("当前没有可见启动项；仍可恢复或清理已有偏好。", 12f))
                addView(button("编辑别名、隐藏与图标") { SearchSettingsNavigation.editAppAppearance(this@SearchPersonalActivity, entry.packageName, appLabels[entry.packageName] ?: entry.label) })
                if (apps.containsKey(entry.packageName)) addView(button("恢复此应用默认偏好") {
                    confirm("恢复默认偏好？", "将移除别名、置顶与隐藏，不卸载应用。") {
                        mutate("已恢复", { SearchAppChoices.update(applicationContext, apps[entry.packageName],
                            SearchPersonalPolicy.AppChoice(entry.packageName, entry.label)) })
                    }
                })
            }
        }
        paging(rows.size, 40)
    }
    private fun renderPins(needle: String) {
        body.addView(button("核对与修复系统固定") { navigate("audit") })
        val rows = shortcuts.filter { needle in SearchPersonalPolicy.fold("${it.label} ${it.owner}") }
        if (rows.isEmpty()) body.addView(label("暂无匹配的系统入口。请先从发现或完整目录添加到清单。", 14f))
        pageRows(rows, 40).forEach { ref ->
            card(ref.label, ref.owner + if (pins.containsKey(ref.key)) "\n已保存系统固定回执；每次启动仍由系统核验" else "\n仅保存引用，未记录系统固定") {
                val image = ImageView(this@SearchPersonalActivity).apply { contentDescription = "${ref.label} 图标" }
                addView(image, LinearLayout.LayoutParams(dp(40), dp(40)))
                val item = NativeLocalSearch.Item("shortcut", ref.label, "系统入口", packageName = ref.owner, shortcutId = ref.id)
                icons.imageTarget(image, item, OmniUiPreferences.peek(),
                    SearchIconOverrides.peek(applicationContext, ref.key)?.let { mapOf(ref.key to it) }.orEmpty(),
                    OmniPalette.current(this@SearchPersonalActivity).text, 36)
                addView(button("编辑图标") { SearchSettingsNavigation.editAppearance(this@SearchPersonalActivity,
                    ref.key, ref.label, ref.owner, "app:${ref.owner}") })
                addView(button("打开") {
                    if (opening || !resumed) return@button
                    opening = true
                    val session = epoch
                    NativeSystemShortcutStore.openAsync(this@SearchPersonalActivity, ref, { resumed && session == epoch }) { result ->
                        opening = false
                        if (resumed && session == epoch) result.onFailure { error = it.message; render() }
                    }
                })
                addView(button(if (pins.containsKey(ref.key)) "重新确认系统固定" else "固定到 Search") {
                    confirm("固定到 Search？", "这会为 Search 固定所选系统快捷方式，并保留本应用已有的其他固定项。系统允许时，撤销助手后仍可启动；目标停用、删除或系统限制会导致失效。") {
                        mutate("系统固定回执已保存；仍需按设备验证", { NativeSystemShortcutStore.pin(applicationContext, ref) })
                    }
                })
                if (pins.containsKey(ref.key)) addView(button("取消系统固定，保留清单") {
                    confirm("取消系统固定？", "需要当前助手/快捷方式访问资格；只取消此项，不影响其他固定项。") {
                        mutate("已取消固定，清单保留", { NativeSystemShortcutStore.unpin(applicationContext, ref) })
                    }
                })
                addView(button(if (pins.containsKey(ref.key)) "先取消系统固定后移除" else "从清单移除") {
                    confirm("移除引用？", "只删除 Search 清单引用，不自动取消系统固定。有固定回执的条目必须先取消固定，以保留可管理记录。") {
                        mutate("已移除清单引用", { NativeSystemShortcutStore.remove(applicationContext, ref) })
                    }
                }.apply { isEnabled = !busy && !pins.containsKey(ref.key) })
            }
        }
        paging(rows.size, 40)
    }
    private fun renderPinAudit(needle: String) {
        val snapshot = pinAudit ?: return
        body.addView(button("重新核对（不修改记录）") { reload() })
        val rows = snapshot.rows().filter {
            needle in SearchPersonalPolicy.fold(it.key + " " + (it.system?.label ?: it.local?.label).orEmpty())
        }
        if (rows.isEmpty()) body.addView(label("没有匹配的系统固定或本地引用", 14f))
        pageRows(rows, 20).forEach { row ->
            val description = when (row.state) {
                SearchPinAuditPolicy.State.MATCHED -> "系统固定、名称与本地回执一致（本次核对）"
                SearchPinAuditPolicy.State.ORPHAN -> "系统已有 Search 固定项，但本地清单缺失"
                SearchPinAuditPolicy.State.MISSING_RECEIPT -> "系统已固定，但本地缺少回执"
                SearchPinAuditPolicy.State.CHANGED -> "名称、签名或资料身份变化；需明确确认当前目标"
                SearchPinAuditPolicy.State.STALE_RECEIPT -> "系统完整列表中无此固定项，本地仍保留旧回执"
                SearchPinAuditPolicy.State.UNPINNED -> "仅本地引用，无系统固定；无需修复回执"
                SearchPinAuditPolicy.State.DISABLED -> "系统入口已停用；不自动恢复或启动"
            }
            card(row.system?.label ?: row.local?.label.orEmpty(), row.key + "\n" + description) {
                if (SearchPinAuditPolicy.mayRecover(row)) addView(button("恢复引用 / 更新回执") {
                    confirm("采用当前系统目标？", row.key + "\n" + description +
                        "\n只同步当前系统已固定项，不向系统新增固定，也不恢复助手权限。") {
                        mutate("本地记录已修复；启动仍由系统核验", {
                            NativeSystemShortcutStore.repair(applicationContext, snapshot, row.key)
                        })
                    }
                })
                if (SearchPinAuditPolicy.mayClearProof(row)) addView(button("清理失效回执，保留引用") {
                    confirm("清理本地旧回执？", "将再次读取系统完整固定列表，确认没有该项后只清除本地回执；保留清单，不删除其他固定项。") {
                        mutate("失效回执已清理，清单引用保留", {
                            NativeSystemShortcutStore.repair(applicationContext, snapshot, row.key)
                        })
                    }
                })
            }
        }
        paging(rows.size, 20)
    }

    private fun renderEditor() {
        val entry = draft ?: return
        body.addView(label(entry.label, 18f)); body.addView(label(entry.packageName, 12f))
        aliasInput = EditText(this).apply {
            hint = "应用别名（留空恢复原名检索）"; setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(80)); setText(entry.alias)
            OmniNativeUi.styleGlassInput(this@SearchPersonalActivity, this, OmniPalette.current(this@SearchPersonalActivity))
            isEnabled = !busy
        }.also(body::addView)
        pinnedInput = CheckBox(this).apply { setTextColor(OmniPalette.current(this@SearchPersonalActivity).text); text = "置顶（同等相关性优先，空搜索可展示）"; isChecked = entry.pinned; isEnabled = !busy && !entry.hidden }.also(body::addView)
        hiddenInput = CheckBox(this).apply {
            setTextColor(OmniPalette.current(this@SearchPersonalActivity).text)
            text = "从应用结果隐藏"; isChecked = entry.hidden; isEnabled = !busy
            setOnCheckedChangeListener { _, checked ->
                if (checked) pinnedInput?.isChecked = false
                pinnedInput?.isEnabled = !checked && !busy
                if (!checked) hideShortcutsInput?.isChecked = false
                hideShortcutsInput?.isEnabled = checked && !busy
            }
        }.also(body::addView)
        hideShortcutsInput = CheckBox(this).apply {
            setTextColor(OmniPalette.current(this@SearchPersonalActivity).text)
            text = "同时隐藏首页和搜索结果中的快捷入口"
            isChecked = entry.hideShortcuts; isEnabled = !busy && entry.hidden
        }.also(body::addView)
        body.addView(label("发现/管理页仍可查看和恢复；不关闭已配置的关键词搜索来源，也不删除入口。", 12f))
        body.addView(button("保存应用偏好") {
            captureDraft()
            val changed = draft ?: return@button
            val before = expected
            mutate("应用偏好已保存", { SearchAppChoices.update(applicationContext, before, changed) }) {
                page = "apps"; draft = null; expected = null
                aliasInput = null; pinnedInput = null; hiddenInput = null; hideShortcutsInput = null
            }
        })
    }
    private fun captureDraft() {
        if (page != "edit") return
        val value = draft ?: return
        val alias = aliasInput?.text?.toString() ?: value.alias
        draft = value.copy(alias = alias, pinned = pinnedInput?.isChecked ?: value.pinned,
            hidden = hiddenInput?.isChecked ?: value.hidden,
            hideShortcuts = hideShortcutsInput?.isChecked ?: value.hideShortcuts)
    }
    private fun <T> pageRows(rows: List<T>, size: Int): List<T> {
        pageIndex = pageIndex.coerceIn(0, ((rows.size - 1).coerceAtLeast(0) / size))
        return rows.drop(pageIndex * size).take(size)
    }
    private fun paging(count: Int, size: Int) {
        if (count <= size) return
        body.addView(label("第 ${pageIndex + 1} / ${(count + size - 1) / size} 页 · $count 项", 12f))
        body.addView(button("上一页") { pageIndex--; render(); scroll.scrollTo(0, 0) }.apply { isEnabled = pageIndex > 0 })
        body.addView(button("下一页") { pageIndex++; render(); scroll.scrollTo(0, 0) }.apply { isEnabled = (pageIndex + 1) * size < count })
    }
    private fun card(title: String, detail: String, actions: LinearLayout.() -> Unit) {
        val p = OmniPalette.current(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
            background = OmniNativeUi.glassBackground(this@SearchPersonalActivity, p, 16, false)
            addView(label(title, 16f)); addView(label(detail, 12f)); actions()
        }
        body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    private fun confirm(title: String, detail: String, action: () -> Unit) {
        if (busy || !resumed) return
        modal?.dismiss()
        modal = AlertDialog.Builder(this).setTitle(title).setMessage(detail)
            .setPositiveButton("确认") { _, _ -> if (resumed) action() }.setNegativeButton("取消", null).show()
    }
    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(OmniPalette.current(this@SearchPersonalActivity).text)
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; textSize = 13f; minHeight = dp(48); isEnabled = !busy
        OmniNativeUi.styleGlassButton(this@SearchPersonalActivity, this, OmniPalette.current(this@SearchPersonalActivity))
        setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
