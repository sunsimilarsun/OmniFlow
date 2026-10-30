package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
        // Confirmed saves must finish even when the settings page is closed.
        io.shutdown()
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
        (rows.parent as? ScrollView)?.setBackgroundColor(palette.screen)
        heading("Search · 设置")
        description("独立 Search APK · 所有配置与搜索入口均由 Search 管理。")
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
        heading("搜索来源与快捷入口（" + rules.size + "）")
        description("网页搜索、应用内部搜索与一键快捷动作使用同一份有序列表。" +
            "悬浮栏只显示能接收关键词的来源，点击立即搜索；左侧始终是默认来源。")
        if (loading || ruleWriteInFlight)
            description("规则正在保存或刷新，暂时不能修改。")
        actionButton("＋ 添加搜索来源或快捷入口", mutatesRules = true) { showAddEntry() }
        rules.forEachIndexed { index, rule -> showRule(rule, index) }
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

    private fun showAddEntry() {
        AlertDialog.Builder(this).setTitle("添加搜索来源或快捷入口")
            .setItems(arrayOf("网页搜索引擎", "应用内部搜索", "一键快捷入口")) { _, index ->
                when (index) {
                    0 -> showEditor(null, false)
                    1 -> showAppSearchEditor(null)
                    2 -> showEditor(null, true)
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun showRule(rule: NativeRouteStore.Rule, position: Int) {
        val palette = OmniPalette.current(this, prefs.theme)
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(11))
            background = OmniNativeUi.glassBackground(this@SearchSettingsActivity,
                palette, 17, false)
            alpha = if (rule.enabled) 1f else .72f
        }
        val type = when (rule.actionType) {
            "app_search" -> when (rule.entryType) {
                "public_web" -> "应用公开网页搜索"
                "open_only" -> "打开应用（无关键词）"
                else -> "应用内部搜索"
            }
            "activity", "deepLink" -> "一键快捷入口"
            else -> "网页搜索引擎"
        }
        val name = TextView(this).apply {
            text = rule.name + if (prefs.defaultRuleId == rule.id) "  · 默认" else ""
            textSize = 15f
            setTextColor(palette.text)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        block.addView(name)
        block.addView(TextView(this).apply {
            text = type + " · " + if (rule.enabled) "已启用" else "已停用"
            textSize = 12f
            setTextColor(palette.secondary)
            setPadding(0, dp(4), 0, dp(4))
        })
        block.addView(TextView(this).apply {
            text = when (rule.actionType) {
                "activity" -> rule.packageName.orEmpty() + " / " + rule.targetClass.orEmpty()
                "app_search" -> rule.packageName.orEmpty() + " · " + rule.entryType
                else -> rule.urlTemplate.take(100)
            }
            textSize = 11f
            setTextColor(palette.muted)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        fun actionRow(vararg actions: Pair<String, () -> Unit>) {
            val toolbar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(9), 0, 0)
            }
            for ((label, handler) in actions) toolbar.addView(
                miniButton(label, handler), LinearLayout.LayoutParams(0, dp(42), 1f))
            block.addView(toolbar)
        }
        val canDefault = rule.acceptsQuery
        if (canDefault) {
            actionRow(
                (if (prefs.defaultRuleId == rule.id) "默认方式" else "设为默认") to {
                    if (rule.enabled) updatePrefs { it.copy(defaultRuleId = rule.id) }
                    else toast("请先启用这个搜索来源")
                },
                "编辑" to { editRule(rule) },
                "删除" to { confirmDelete(rule) })
        } else actionRow("编辑" to { editRule(rule) }, "删除" to { confirmDelete(rule) })
        actionRow("↑ 上移" to { moveRule(position, -1) },
            "↓ 下移" to { moveRule(position, 1) })
        block.addView(ruleControl(Switch(this).apply {
            text = if (rule.enabled) "已启用" else "已停用"
            isChecked = rule.enabled
            setTextColor(palette.text)
            setOnCheckedChangeListener { _, enabled ->
                saveRules(rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
            }
        }))
        if (rule.acceptsQuery) block.addView(ruleControl(Switch(this).apply {
            text = "显示在悬浮搜索栏 · 点击直接搜索"
            textSize = 12f
            setTextColor(palette.secondary)
            isChecked = rule.showInDock
            setOnCheckedChangeListener { _, show ->
                saveRules(rules.map { if (it.id == rule.id) it.copy(showInDock = show) else it })
            }
        }))
        rows.addView(block, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(9) })
    }

    private fun editRule(rule: NativeRouteStore.Rule) {
        if (rule.actionType == "app_search") showAppSearchEditor(rule)
        else showEditor(rule, rule.actionType == "activity")
    }

    private fun moveRule(index: Int, delta: Int) {
        val target = index + delta
        if (target !in rules.indices) return
        val next = rules.toMutableList()
        val moved = next.removeAt(index)
        next.add(target, moved)
        saveRules(next)
    }

    private fun showEditor(existing: NativeRouteStore.Rule?, activityEntry: Boolean) {
        val deepLinkEntry = existing?.actionType == "deepLink"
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
            field(if (deepLinkEntry) "已确认的公开链接（不传关键词）" else "https://example.com/search?q={query}",
                existing?.urlTemplate ?: "https://www.google.com/search?q={query}")
            else null
        val targetPackage = field("目标包名（指定 App 时填写）",
            existing?.packageName.orEmpty())
        val targetClass = if (activityEntry || deepLinkEntry)
            field("公开 Activity 全限定类名", existing?.targetClass.orEmpty())
            else null
        if (activityEntry) {
            fields.addView(Button(this).apply {
                isAllCaps = false
                text = "选择已安装应用（自动填入公开启动入口）"
                setOnClickListener {
                    pickInstalledSearchApp { pkg, appName ->
                        val activity = packageManager.getLaunchIntentForPackage(pkg)?.component
                        if (activity == null) toast("该应用未提供公开的启动入口")
                        else {
                            targetPackage.setText(pkg)
                            targetClass?.setText(activity.className)
                            if (name.text.isBlank()) name.setText(appName)
                        }
                    }
                }
            })
            fields.addView(TextView(this).apply {
                text = "仅能自动选择系统公开的应用主页入口；二级快捷方式受 Android Shortcut Host 资格限制，不能推断隐藏 Activity。"
                textSize = 12f
                setPadding(0, dp(5), 0, dp(7))
                setTextColor(OmniPalette.current(this@SearchSettingsActivity, prefs.theme).secondary)
            })
        }
        val modeOptions = listOf("system", "specifiedApp", "internalBrowser")
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("系统浏览器", "指定 App", "OmniFlow Browser（可选）"))
            setSelection(if (activityEntry || deepLinkEntry) 1 else
                modeOptions.indexOf(existing?.mode ?: "system").coerceAtLeast(0))
            isEnabled = !activityEntry && !deepLinkEntry
        }
        fields.addView(mode, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(55)))
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增搜索来源" else "编辑搜索来源")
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
                    mode = if (activityEntry || deepLinkEntry) "specifiedApp"
                        else modeOptions[mode.selectedItemPosition],
                    actionType = if (deepLinkEntry) "deepLink" else if (activityEntry) "activity" else "url",
                    packageName = targetPackage.text.toString().trim().ifBlank { null },
                    targetClass = targetClass?.text?.toString()?.trim()?.ifBlank { null },
                    enabled = existing?.enabled ?: true,
                    iconKey = existing?.iconKey ?: if (activityEntry) "app" else "globe",
                    showInDock = existing?.showInDock ?: !activityEntry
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

    /** Configure only public/documented search entry points.
     * No target-app private data, click automation, or inferred magic Extras. */
    private fun showAppSearchEditor(existing: NativeRouteStore.Rule?) {
        val wrap = ScrollView(this)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(7), dp(17), dp(9))
        }
        wrap.addView(fields)
        fun input(hint: String, value: String = ""): EditText = EditText(this).apply {
            this.hint = hint
            setSingleLine(true)
            textSize = 14f
            setText(value)
            fields.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54)))
        }
        val name = input("显示名称，例如 地图搜索", existing?.name.orEmpty())
        val alias = input("搜索别名（可选，例如 map）", existing?.alias.orEmpty())
        val packageName = input("目标包名，例如 com.example.maps",
            existing?.packageName.orEmpty())
        val pick = Button(this).apply {
            text = "从已安装应用中选择"
            setOnClickListener {
                pickInstalledSearchApp { pkg, title ->
                    packageName.setText(pkg)
                    if (name.text.isBlank()) name.setText(title + " 搜索")
                }
            }
        }
        fields.addView(pick)
        fields.addView(TextView(this).apply {
            text = "仅配置目标 App 已公开且支持的搜索接口；不能把任意 Activity 当作搜索入口。"
            textSize = 12f
            setPadding(0, dp(9), 0, dp(9))
            setTextColor(OmniPalette.current(this@SearchSettingsActivity, prefs.theme).secondary)
        })
        val types = listOf("public_intent", "public_deeplink",
            "public_activity", "public_web", "open_only")
        val titles = listOf("公开搜索 Intent", "公开 Deep Link",
            "公开 Activity + Extras", "公开网页搜索", "仅打开 App（不传关键词）")
        val method = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item, titles)
            setSelection(types.indexOf(existing?.entryType ?: "public_intent").coerceAtLeast(0))
        }
        fields.addView(method)
        val url = input("公开 URI/HTTPS 模板，使用 {query}",
            existing?.urlTemplate.orEmpty())
        val action = input("公开搜索 Action（默认 ACTION_SEARCH）",
            existing?.intentAction.orEmpty())
        val extraKey = input("关键词 Extra 名称（例如 query）",
            existing?.queryKey ?: "query")
        val activityClass = input("公开 Activity 全限定类名",
            existing?.targetClass.orEmpty())
        val dockSwitch = Switch(this).apply {
            text = "显示在悬浮搜索栏 · 点击立即搜索"
            isChecked = existing?.showInDock ?: true
        }
        fields.addView(dockSwitch)
        fun updateFields() {
            val type = types[method.selectedItemPosition.coerceIn(types.indices)]
            url.visibility = if (type in setOf("public_deeplink", "public_web")) View.VISIBLE else View.GONE
            action.visibility = if (type in setOf("public_intent", "public_activity")) View.VISIBLE else View.GONE
            extraKey.visibility = action.visibility
            activityClass.visibility = if (type == "public_activity") View.VISIBLE else View.GONE
            dockSwitch.visibility = if (type == "open_only") View.GONE else View.VISIBLE
        }
        method.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?,
                                        position: Int, id: Long) { updateFields() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateFields()
        fun draft(): NativeRouteStore.Rule {
            val type = types[method.selectedItemPosition.coerceIn(types.indices)]
            return NativeRouteStore.Rule(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.text.toString().trim(),
                alias = alias.text.toString().trim(),
                urlTemplate = if (type in setOf("public_deeplink", "public_web"))
                    url.text.toString().trim() else "",
                mode = if (type == "public_web") "system" else "specifiedApp",
                actionType = "app_search",
                packageName = packageName.text.toString().trim().ifBlank { null },
                targetClass = if (type == "public_activity")
                    activityClass.text.toString().trim().ifBlank { null } else null,
                enabled = existing?.enabled ?: true,
                iconKey = existing?.iconKey ?: "app",
                entryType = type,
                intentAction = if (type in setOf("public_intent", "public_activity"))
                    action.text.toString().trim() else "",
                queryKey = if (type in setOf("public_intent", "public_activity"))
                    extraKey.text.toString().trim() else "query",
                showInDock = type != "open_only" && dockSwitch.isChecked)
        }
        fun nextRules(rule: NativeRouteStore.Rule) = if (existing == null) rules + rule
            else rules.map { if (it.id == existing.id) rule else it }
        val preview = Button(this).apply {
            text = "验证配置并预览传参（不启动 App）"
            setOnClickListener {
                runCatching {
                    val rule = draft()
                    NativeRouteStore.validateAll(nextRules(rule))
                    val result = NativeRouteStore.resolve("中文 搜索 & 空格",
                        rule, nextRules(rule), honorAlias = false)
                    val payload = if (rule.entryType in setOf("public_deeplink", "public_web"))
                        "生成地址：" + result.url
                    else if (rule.entryType == "open_only") "只打开目标应用主页；不传关键词"
                    else "Action：" + rule.intentAction.ifBlank { "android.intent.action.SEARCH" } +
                        "\nExtra " + rule.queryKey + "：中文 搜索 & 空格"
                    "目标：" + rule.packageName + "\n方式：" + rule.entryType +
                        "\n" + payload + "\n此预览不代表目标 App 已验证支持。"
                }.onSuccess { explanation ->
                    AlertDialog.Builder(this@SearchSettingsActivity)
                        .setTitle("应用内部搜索预览")
                        .setMessage(explanation).setPositiveButton("关闭", null).show()
                }.onFailure { error ->
                    toast("配置校验失败：" + (error.message ?: "格式不正确"))
                }
            }
        }
        fields.addView(preview)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增应用内部搜索" else "编辑应用内部搜索")
            .setView(wrap).setPositiveButton("保存", null)
            .setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rule = draft()
                val next = nextRules(rule)
                runCatching { NativeRouteStore.validateAll(next) }
                    .onFailure { toast("配置无效：" + (it.message ?: "请检查输入")) }
                    .onSuccess {
                        dialog.dismiss()
                        saveRules(next)
                    }
            }
        }
        dialog.show()
    }

    private fun pickInstalledSearchApp(onPick: (String, String) -> Unit) {
        io.execute {
            val outcome = runCatching {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                @Suppress("DEPRECATION")
                val visible = pm.queryIntentActivities(intent, 0)
                visible.filter { it.activityInfo != null && it.activityInfo.enabled }
                    .distinctBy { it.activityInfo.packageName }.take(250)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .sortedBy { it.second }
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                outcome.onFailure { toast("读取可见应用失败：" + it.javaClass.simpleName) }
                    .onSuccess { apps ->
                        if (apps.isEmpty()) { toast("没有可枚举的应用，请手动输入包名"); return@onSuccess }
                        AlertDialog.Builder(this).setTitle("选择目标应用")
                            .setItems(apps.map { it.second + " · " + it.first }.toTypedArray()) { _, index ->
                                onPick(apps[index].first, apps[index].second)
                            }.setNegativeButton("取消", null).show()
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
        val p = OmniPalette.current(this, prefs.theme)
        rows.addView(TextView(this).apply {
            text = label
            textSize = 17f
            setTextColor(p.text)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(3), dp(18), dp(3), dp(10))
        })
    }

    private fun description(label: String) {
        val p = OmniPalette.current(this, prefs.theme)
        rows.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(p.secondary)
            setPadding(dp(3), dp(5), dp(3), dp(16))
        })
    }

    private fun actionButton(label: String, mutatesRules: Boolean = false, action: () -> Unit) {
        val p = OmniPalette.current(this, prefs.theme)
        val button = Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(p.text)
            background = OmniNativeUi.glassBackground(this@SearchSettingsActivity, p, 14, false)
            setOnClickListener { action() }
        }
        rows.addView(if (mutatesRules) ruleControl(button) else button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
                bottomMargin = dp(8)
            })
    }

    private fun miniButton(label: String, action: () -> Unit): Button {
        val p = OmniPalette.current(this, prefs.theme)
        return ruleControl(Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            setTextColor(p.text)
            background = OmniNativeUi.background(this@SearchSettingsActivity, p.wash, 10, p.line)
            setOnClickListener { action() }
            minWidth = 0
            minimumWidth = 0
        })
    }

    private fun <T : View> ruleControl(view: T): T = view.also {
        it.isEnabled = !loading && !ruleWriteInFlight
    }

    private fun settingSwitch(label: String, selected: Boolean, action: (Boolean) -> Unit) {
        val p = OmniPalette.current(this, prefs.theme)
        rows.addView(Switch(this).apply {
            text = label
            isChecked = selected
            textSize = 13f
            setTextColor(p.text)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = OmniNativeUi.glassBackground(this@SearchSettingsActivity,p,14,false)
            setOnCheckedChangeListener { _, value -> action(value) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)).apply {
            bottomMargin = dp(7)
        })
    }

    private fun toast(text: String) {
        if (!isFinishing && !isDestroyed)
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + .5f).toInt()
}
