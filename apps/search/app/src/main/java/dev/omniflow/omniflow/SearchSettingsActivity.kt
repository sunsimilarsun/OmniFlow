package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors

/** Search-owned native settings: no Flutter preferences writer and no Core screen. */
class SearchSettingsActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-search-settings").apply { isDaemon = true }
    }
    private lateinit var rows: LinearLayout
    private var rules = emptyList<NativeRouteStore.Rule>()
    private var prefs = SearchUiPreferences()
    private var loading = true
    private var ruleWriteInFlight = false
    private var generation = 0L
    private var pendingScope: String? = null

    companion object {
        private const val PERMISSION_CODE = 3171
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(36))
        }
        scroll.addView(rows)
        setContentView(scroll)
        renderLoading()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        generation++
        io.shutdownNow()
        super.onDestroy()
    }

    private fun reload() {
        val id = ++generation
        loading = true
        if (rules.isEmpty()) renderLoading() else render()
        io.execute {
            val result = runCatching {
                NativeRouteStore.loadAll(applicationContext) to
                    OmniUiPreferences.read(applicationContext)
            }
            ui.post {
                if (isFinishing || isDestroyed || generation != id) return@post
                loading = false
                ruleWriteInFlight = false
                result.onSuccess { (r, p) ->
                    rules = r
                    prefs = p
                    render()
                }.onFailure { error ->
                    rows.removeAllViews()
                    heading("搜索配置读取失败")
                    description("现有配置未覆盖：" + (error.message ?: "未知错误"))
                    actionButton("重试") { reload() }
                    actionButton("明确恢复默认规则", mutatesRules = true) {
                        AlertDialog.Builder(this).setTitle("覆盖当前搜索规则？")
                            .setMessage("仅重置 Search 的搜索来源；不读取或迁移旧 Core 数据。")
                            .setPositiveButton("确认重置") { _, _ ->
                                saveRules(NativeRouteStore.defaults())
                            }.setNegativeButton("取消", null).show()
                    }
                }
            }
        }
    }

    private fun renderLoading() {
        rows.removeAllViews()
        heading("OmniFlow Search 设置")
        description("正在读取独立 Search APK 的规则与偏好")
    }

    private fun render() {
        rows.removeAllViews()
        val palette = OmniPalette.current(this, prefs.theme)
        rows.setBackgroundColor(palette.screen)
        heading("OmniFlow Search 设置")
        description("此页面只修改 Search 自己的规则和权限，不依赖 Core 或其他 APK。")
        heading("本机搜索范围")
        settingSwitch("已安装应用和系统入口", prefs.scopes.apps) { enable ->
            updatePrefs { p -> p.copy(scopes = p.scopes.copy(apps = enable)) }
        }
        settingSwitch("联系人搜索（需授权）", prefs.scopes.contacts) { enable ->
            changeSensitiveScope("contacts", Manifest.permission.READ_CONTACTS, enable)
        }
        settingSwitch("日程搜索（需授权）", prefs.scopes.calendar) { enable ->
            changeSensitiveScope("calendar", Manifest.permission.READ_CALENDAR, enable)
        }
        heading("显示与搜索行为")
        settingSwitch("来源栏显示名称", prefs.showSourceLabels) { enable ->
            updatePrefs { p -> p.copy(showSourceLabels = enable) }
        }
        actionButton("选择浅色 / 深色 / 跟随系统") { showThemePicker() }
        heading("搜索来源（" + rules.size + "）")
        if (loading || ruleWriteInFlight)
            description("规则正在保存或刷新，请稍后再修改搜索来源。")
        actionButton("新增网页搜索引擎", mutatesRules = true) { showEditor(null, "url") }
        actionButton("新增 App Activity 快捷入口", mutatesRules = true) {
            showEditor(null, "activity")
        }
        actionButton("新增 Deep Link 快捷入口", mutatesRules = true) {
            showEditor(null, "deepLink")
        }
        for (rule in rules) showRule(rule)
        heading("规则备份和维护")
        actionButton("复制规则 JSON") { exportRules() }
        actionButton("从 JSON 导入（会覆盖）", mutatesRules = true) { showImportDialog() }
        actionButton("恢复默认网页来源", mutatesRules = true) {
            AlertDialog.Builder(this).setTitle("恢复默认来源？")
                .setMessage("此操作将覆盖全部现有来源；请先复制 JSON 备份。")
                .setPositiveButton("确认覆盖") { _, _ ->
                    saveRules(NativeRouteStore.defaults())
                }.setNegativeButton("取消", null).show()
        }
        description("Android 应用快捷方式受系统 Shortcut Host 资格约束。" +
            " 未获得资格时可以添加已知且公开的 Activity 或 Deep Link 入口。" +
            " 不会绕过目标 App 权限或通过无障碍模拟点击。")
    }

    private fun showRule(rule: NativeRouteStore.Rule) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setBackgroundColor(if (rule.enabled) Color.rgb(232, 240, 236)
                else Color.rgb(227, 229, 228))
        }
        val defaultText = if (prefs.defaultRuleId == rule.id) "（默认）" else ""
        block.addView(TextView(this).apply {
            text = rule.name + " " + defaultText
            textSize = 17f
            setTextColor(Color.rgb(23, 49, 44))
        })
        block.addView(TextView(this).apply {
            text = when (rule.actionType) {
                "activity" -> "Activity · " + rule.packageName.orEmpty() +
                    "/" + rule.targetClass.orEmpty()
                "deepLink" -> "Deep Link · " + rule.packageName.orEmpty() +
                    " · " + rule.urlTemplate.take(120)
                else -> "网页来源 · " + rule.urlTemplate.take(140)
            }
            textSize = 12f
            setTextColor(Color.DKGRAY)
        })
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (rule.actionType == "url") toolbar.addView(miniButton("设为默认") {
            updatePrefs { p -> p.copy(defaultRuleId = rule.id) }
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        toolbar.addView(miniButton("编辑") {
            showEditor(rule, rule.actionType)
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        toolbar.addView(miniButton("删除") { confirmDelete(rule) },
            LinearLayout.LayoutParams(0, dp(46), 1f))
        block.addView(toolbar)
        block.addView(ruleControl(Switch(this).apply {
            text = if (rule.enabled) "参与搜索" else "已停用"
            isChecked = rule.enabled
            setOnCheckedChangeListener { _, checked ->
                saveRules(rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it })
            }
        }))
        rows.addView(block, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
    }

    private fun showEditor(existing: NativeRouteStore.Rule?, actionType: String) {
        require(actionType in setOf("url", "activity", "deepLink"))
        val activityEntry = actionType == "activity"
        val linkEntry = actionType == "deepLink"
        val wrap = ScrollView(this)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        wrap.addView(fields)
        fun field(hint: String, value: String): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                setSingleLine(true)
                textSize = 14f
                fields.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
            }
        val name = field("显示名称", existing?.name.orEmpty())
        val alias = field("快捷别名（可留空）", existing?.alias.orEmpty())
        val template = if (!activityEntry)
            field(
                if (linkEntry) "例：obsidian://open?vault=工作笔记（具体格式以目标 App 为准）"
                else "https://example.com/search?q={query}",
                existing?.urlTemplate ?: if (linkEntry) "" else
                    "https://www.google.com/search?q={query}"
            ) else null
        if (linkEntry) fields.addView(TextView(this).apply {
            text = "只使用目标 App 公开支持的 URI；必须指定目标包名。" +
                "静态链接可直接打开；需要词语的位置写 {query}。" +
                "不支持 Intent URI、file/content URI、电话短信和自动支付。"
            textSize = 12f
            setPadding(0, dp(6), 0, dp(10))
        })
        val targetPackage = field("目标包名（指定 App 时填写）",
            existing?.packageName.orEmpty())
        if (activityEntry || linkEntry) fields.addView(Button(this).apply {
            text = "从已安装应用选择目标包名"
            setOnClickListener { chooseTargetPackage(targetPackage) }
        })
        val targetClass = if (activityEntry)
            field("公开 Activity 全限定类名", existing?.targetClass.orEmpty())
            else null
        val modeOptions = listOf("system", "specifiedApp", "internalBrowser")
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("系统浏览器", "指定 App", "OmniFlow Browser（可选）"))
            setSelection(if (activityEntry || linkEntry) 1 else
                modeOptions.indexOf(existing?.mode ?: "system").coerceAtLeast(0))
            isEnabled = !activityEntry && !linkEntry
        }
        fields.addView(mode, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(55)))
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) when (actionType) {
                "activity" -> "新增 Activity 快捷入口"
                "deepLink" -> "新增 Deep Link 快捷入口"
                else -> "新增网页搜索来源"
            } else "编辑搜索来源")
            .setView(wrap)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val result = NativeRouteStore.Rule(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.text.toString().trim(),
                    alias = alias.text.toString().trim(),
                    urlTemplate = template?.text?.toString()?.trim().orEmpty(),
                    mode = if (activityEntry || linkEntry) "specifiedApp"
                        else modeOptions[mode.selectedItemPosition],
                    actionType = actionType,
                    packageName = targetPackage.text.toString().trim().ifBlank { null },
                    targetClass = targetClass?.text?.toString()?.trim()?.ifBlank { null },
                    enabled = existing?.enabled ?: true,
                    iconKey = existing?.iconKey ?: if (activityEntry || linkEntry) "app" else "globe"
                )
                val next = if (existing == null) rules + result
                    else rules.map { if (it.id == existing.id) result else it }
                val validation = runCatching { NativeRouteStore.validateAll(next) }
                validation.onFailure { failure ->
                    toast("配置无效：" + (failure.message ?: "请检查输入"))
                }.onSuccess {
                    dialog.dismiss()
                    saveRules(next)
                }
            }
        }
        dialog.show()
    }

    /** Installed launcher apps only; no QUERY_ALL_PACKAGES or private component enumeration. */
    private fun chooseTargetPackage(target: EditText) {
        io.execute {
            val result = runCatching {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                val pm = packageManager
                val found = if (Build.VERSION.SDK_INT >= 33)
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                else pm.queryIntentActivities(intent, 0)
                found.asSequence().mapNotNull { entry ->
                    val pkg = entry.activityInfo?.packageName ?: return@mapNotNull null
                    val label = runCatching { entry.loadLabel(pm)?.toString()?.take(80) }.getOrNull() ?: pkg
                    pkg to label
                }.distinctBy { it.first }.take(512)
                    .sortedWith(compareBy({ it.second }, { it.first })).toList()
            }
            ui.post {
                if (isFinishing || isDestroyed || !target.isAttachedToWindow) return@post
                result.onSuccess { apps ->
                    if (apps.isEmpty()) {
                        toast("系统未返回可选择的启动应用，请手动填写目标包名")
                        return@onSuccess
                    }
                    val container = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(6))
                    }
                    val search = EditText(this).apply {
                        hint = "按应用名或包名筛选"
                        setSingleLine(true)
                    }
                    val list = ListView(this)
                    val adapter = ArrayAdapter<String>(
                        this, android.R.layout.simple_list_item_1, mutableListOf<String>())
                    list.adapter = adapter
                    var visible = apps
                    fun filter(value: String) {
                        visible = apps.filter { it.first.contains(value, ignoreCase = true) ||
                            it.second.contains(value, ignoreCase = true) }
                        adapter.clear()
                        adapter.addAll(visible.map { it.second + "  ·  " + it.first })
                        adapter.notifyDataSetChanged()
                    }
                    filter("")
                    search.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int,
                                                       count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int,
                                                   count: Int) { filter(s?.toString().orEmpty()) }
                        override fun afterTextChanged(s: Editable?) {}
                    })
                    container.addView(search)
                    container.addView(list, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp((resources.configuration.screenHeightDp / 2).coerceIn(180, 380))))
                    val chooser = AlertDialog.Builder(this).setTitle("选择目标 App")
                        .setView(container).setNegativeButton("取消", null).create()
                    list.setOnItemClickListener { _, _, position, _ ->
                        val selected = visible.getOrNull(position) ?: return@setOnItemClickListener
                        target.setText(selected.first)
                        chooser.dismiss()
                    }
                    chooser.show()
                }.onFailure {
                    toast("读取应用列表失败，请手动输入目标包名")
                }
            }
        }
    }

    private fun confirmDelete(rule: NativeRouteStore.Rule) {
        if (rules.size <= 1) { toast("至少保留一条来源"); return }
        AlertDialog.Builder(this).setTitle("删除来源？")
            .setMessage("删除 " + rule.name + " 后不会自动替换默认来源。")
            .setPositiveButton("删除") { _, _ ->
                saveRules(rules.filterNot { it.id == rule.id })
            }.setNegativeButton("取消", null).show()
    }

    private fun saveRules(updated: List<NativeRouteStore.Rule>) {
        if (loading || ruleWriteInFlight) {
            toast("规则正在保存或刷新，请稍后重试")
            return
        }
        ruleWriteInFlight = true
        render()
        io.execute {
            val result = runCatching { NativeRouteStore.save(applicationContext, updated) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onFailure { toast("保存失败：" + (it.message ?: "未确认写入")) }
                reload()
            }
        }
    }

    private fun updatePrefs(change: (SearchUiPreferences) -> SearchUiPreferences) {
        io.execute {
            val result = runCatching { OmniUiPreferences.update(applicationContext, change) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { prefs = it; render() }
                    .onFailure { toast("偏好未保存：" + (it.message ?: "未知错误")) }
            }
        }
    }

    private fun changeSensitiveScope(scope: String, permission: String, enable: Boolean) {
        if (!enable) {
            updatePrefs { p -> p.copy(scopes = when (scope) {
                "contacts" -> p.scopes.copy(contacts = false)
                else -> p.scopes.copy(calendar = false)
            }) }
            return
        }
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            enableSensitiveScope(scope)
        } else {
            pendingScope = scope
            requestPermissions(arrayOf(permission), PERMISSION_CODE)
        }
    }

    @Deprecated("Android permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>,
                                            grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_CODE) return
        val scope = pendingScope
        pendingScope = null
        if (scope != null && grantResults.firstOrNull() ==
            PackageManager.PERMISSION_GRANTED) enableSensitiveScope(scope)
        else { toast("系统未授予权限，未启动敏感来源查询"); reload() }
    }

    private fun enableSensitiveScope(scope: String) {
        updatePrefs { p -> p.copy(scopes = if (scope == "contacts")
            p.scopes.copy(contacts = true) else p.scopes.copy(calendar = true)) }
    }

    private fun exportRules() {
        io.execute {
            val result = runCatching { NativeRouteStore.exportJson(applicationContext) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { raw ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow Search JSON", raw))
                    toast("规则已复制，请妥善保管")
                }.onFailure { toast("导出失败：" + (it.message ?: "未知错误")) }
            }
        }
    }

    private fun showImportDialog() {
        val field = EditText(this).apply {
            hint = "粘贴 Search 规则 JSON"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 10
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val dialog = AlertDialog.Builder(this).setTitle("导入规则 JSON")
            .setMessage("导入前会校验全部来源；确认后将覆盖本机规则，不读取旧 Core 数据。")
            .setView(field)
            .setPositiveButton("检查格式", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = field.text.toString()
                val parsed = runCatching { NativeRouteStore.decode(raw) }
                parsed.onFailure { toast("JSON 校验失败：" + (it.message ?: "格式无效")) }
                    .onSuccess { items ->
                        dialog.dismiss()
                        AlertDialog.Builder(this).setTitle("确认覆盖全部来源？")
                            .setMessage("将以 " + items.size + " 条导入规则覆盖当前 " +
                                rules.size + " 条规则。建议先复制 JSON 备份。")
                            .setPositiveButton("确认导入") { _, _ ->
                                saveRules(items)
                            }.setNegativeButton("取消", null).show()
                    }
            }
        }
        dialog.show()
    }

    private fun showThemePicker() {
        val modes = listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)
        AlertDialog.Builder(this).setTitle("Search 外观")
            .setSingleChoiceItems(arrayOf("跟随系统", "浅色", "深色"),
                modes.indexOf(prefs.theme)) { dialog, index ->
                updatePrefs { it.copy(theme = modes[index]) }
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun heading(label: String) {
        rows.addView(TextView(this).apply {
            text = label
            textSize = 19f
            setTextColor(Color.rgb(23, 59, 52))
            setPadding(0, dp(17), 0, dp(9))
        })
    }

    private fun description(label: String) {
        rows.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(5), 0, dp(16))
        })
    }

    private fun actionButton(label: String, mutatesRules: Boolean = false, action: () -> Unit) {
        val button = Button(this).apply { text = label; setOnClickListener { action() } }
        rows.addView(if (mutatesRules) ruleControl(button) else button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
    }

    private fun miniButton(label: String, action: () -> Unit): Button =
        ruleControl(Button(this).apply { text = label; textSize = 11f; setOnClickListener { action() } })

    private fun <T : View> ruleControl(view: T): T = view.also {
        it.isEnabled = !loading && !ruleWriteInFlight
    }

    private fun settingSwitch(label: String, selected: Boolean, action: (Boolean) -> Unit) {
        rows.addView(Switch(this).apply {
            text = label
            isChecked = selected
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, value -> action(value) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
    }

    private fun toast(text: String) {
        if (!isFinishing && !isDestroyed)
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + .5f).toInt()
}
