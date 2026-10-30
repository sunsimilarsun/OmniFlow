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
    private var pickedShortcuts = emptyList<NativePickedShortcutStore.Entry>()
    private var pendingPicker: NativeShortcutPicker.Provider? = null
    private var discoveringShortcutProviders = false
    private var pendingShortcutDraft: NativePickedShortcutStore.Draft? = null
    private var pendingShortcutRequestId: String? = null
    private var pendingShortcutName = ""
    private var pendingShortcutWasSaving = false
    private var shortcutSaveInFlight = false
    private var shortcutConfirmation: AlertDialog? = null
    private var shortcutNameInput: EditText? = null

    companion object {
        private const val PERMISSION_CODE = 3171
        private const val PICK_SHORTCUT_CODE = 3172
        private const val PICK_PACKAGE = "shortcut_picker_package"
        private const val PICK_CLASS = "shortcut_picker_class"
        private const val PICK_LABEL = "shortcut_picker_label"
        private const val DRAFT_LABEL = "shortcut_draft_label"
        private const val DRAFT_OWNER = "shortcut_draft_owner"
        private const val DRAFT_URI = "shortcut_draft_uri"
        private const val DRAFT_REQUEST = "shortcut_draft_request"
        private const val DRAFT_NAME = "shortcut_draft_name"
        private const val DRAFT_SAVING = "shortcut_draft_saving"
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
        savedInstanceState?.let { state ->
            val pkg = state.getString(PICK_PACKAGE)
            val cls = state.getString(PICK_CLASS)
            val title = state.getString(PICK_LABEL)
            if (!pkg.isNullOrBlank() && !cls.isNullOrBlank() && !title.isNullOrBlank())
                pendingPicker = NativeShortcutPicker.Provider(pkg, cls, title)
        }
        renderLoading()
        if (savedInstanceState?.containsKey(DRAFT_URI) == true) {
            runCatching {
                val draft = NativePickedShortcutStore.Draft(
                    savedInstanceState.getString(DRAFT_LABEL).orEmpty(),
                    savedInstanceState.getString(DRAFT_OWNER).orEmpty(),
                    savedInstanceState.getString(DRAFT_URI).orEmpty())
                val requestId = savedInstanceState.getString(DRAFT_REQUEST).orEmpty()
                val name = savedInstanceState.getString(DRAFT_NAME).orEmpty()
                NativePickedShortcutStore.validateDraft(draft)
                require(name.length <= 80) { "快捷方式名称过长" }
                NativePickedShortcutStore.existingRequest(emptyList(), requestId, draft, name)
                showShortcutSaveDialog(draft, requestId, name,
                    savedInstanceState.getBoolean(DRAFT_SAVING))
            }.onFailure { toast("快捷方式草稿无法恢复，请重新选择：" + it.message.orEmpty()) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPicker?.let { provider ->
            outState.putString(PICK_PACKAGE, provider.packageName)
            outState.putString(PICK_CLASS, provider.className)
            outState.putString(PICK_LABEL, provider.label)
        }
        pendingShortcutDraft?.let { draft ->
            outState.putString(DRAFT_LABEL, draft.label)
            outState.putString(DRAFT_OWNER, draft.owner)
            outState.putString(DRAFT_URI, draft.intentUri)
            outState.putString(DRAFT_REQUEST, pendingShortcutRequestId)
            outState.putString(DRAFT_NAME,
                shortcutNameInput?.text?.toString() ?: pendingShortcutName)
            outState.putBoolean(DRAFT_SAVING, pendingShortcutWasSaving)
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        generation++
        // Already confirmed writes must finish across configuration changes.
        io.shutdown()
        shortcutConfirmation?.setOnDismissListener(null)
        shortcutConfirmation?.dismiss()
        shortcutConfirmation = null
        shortcutNameInput = null
        super.onDestroy()
    }

    private fun reload() {
        val id = ++generation
        loading = true
        if (rules.isEmpty()) renderLoading() else render()
        io.execute {
            val result = runCatching {
                Triple(NativeRouteStore.loadAll(applicationContext),
                    OmniUiPreferences.read(applicationContext),
                    NativePickedShortcutStore.load(applicationContext))
            }
            ui.post {
                if (isFinishing || isDestroyed || generation != id) return@post
                loading = false
                ruleWriteInFlight = false
                result.onSuccess { (r, p, selected) ->
                    rules = r
                    prefs = p
                    pickedShortcuts = selected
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
        heading("快速添加")
        actionButton("从入口目录点击添加（推荐）", mutatesRules = true) {
            startActivity(Intent(this, SearchCatalogActivity::class.java))
        }
        actionButton("自动发现应用内部搜索协议", mutatesRules = true) {
            startActivity(Intent(this, SearchCatalogActivity::class.java)
                .putExtra("catalog_category", 2))
        }
        actionButton("由应用选择快捷功能（无需桌面权限）", mutatesRules = true) {
            chooseShortcutProvider()
        }
        description("目录含搜索引擎、自动发现的 Android 搜索入口、公开启动入口和待验证的 App 功能直达候选。" +
            " 公开应用快捷方式由目标 App 自己提供；不要求更换默认桌面。")
        heading("从应用选择的快捷方式（" + pickedShortcuts.size + "）")
        pickedShortcuts.forEach(::showPickedShortcut)
        heading("已添加搜索来源（" + rules.size + "）")
        if (loading || ruleWriteInFlight)
            description("规则正在保存或刷新，请稍后再修改搜索来源。")
        for (rule in rules) showRule(rule)
        heading("高级自定义（手动填写）")
        description("目录中找不到或尚未适配的入口，才需要手动输入包名、Activity 或 URL。")
        actionButton("手动新增网页搜索引擎", mutatesRules = true) { showEditor(null, false) }
        actionButton("手动新增 App Activity 入口", mutatesRules = true) { showEditor(null, true) }
        actionButton("手动新增 App 直达链接", mutatesRules = true) {
            showEditor(null, false, true)
        }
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
        description("系统动态/固定快捷方式只有获授 Launcher Shortcut Host 资格后才能自动读取。" +
            " 普通 Search APK 仍可搜索用户配置的公开 Activity 和 App 直达链接。" +
            " 直达链接是否可用取决于目标 App 的公开入口；不绕过授权或模拟点击。")
    }

    private fun chooseShortcutProvider() {
        if (loading || discoveringShortcutProviders) return
        if (pendingShortcutDraft != null || pendingPicker != null) {
            toast("请先完成或关闭当前快捷方式选择")
            return
        }
        discoveringShortcutProviders = true
        toast("正在读取可创建快捷方式的应用")
        io.execute {
            val outcome = runCatching { NativeShortcutPicker.discover(applicationContext) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                discoveringShortcutProviders = false
                outcome.onFailure {
                    toast("读取快捷方式创建入口失败：" + (it.message ?: "系统暂不可用"))
                }.onSuccess { providers ->
                    if (providers.isEmpty()) {
                        AlertDialog.Builder(this).setTitle("没有可选择的应用")
                            .setMessage("目前没有应用公开 ACTION_CREATE_SHORTCUT 创建入口。" +
                                " 可继续使用设置中的公开 Activity 或 App 直达链接。")
                            .setPositiveButton("确定", null).show()
                        return@onSuccess
                    }
                    val labels = providers.map { it.label + " · " + it.packageName }
                        .toTypedArray()
                    AlertDialog.Builder(this).setTitle("选择应用快捷方式来源")
                        .setItems(labels) { _, index ->
                            val provider = providers[index]
                            pendingPicker = provider
                            try {
                                @Suppress("DEPRECATION")
                                startActivityForResult(
                                    NativeShortcutPicker.createIntent(provider), PICK_SHORTCUT_CODE)
                            } catch (error: RuntimeException) {
                                pendingPicker = null
                                toast("无法打开目标应用的快捷方式选择器：" +
                                    (error.message ?: error.javaClass.simpleName))
                            }
                        }.setNegativeButton("取消", null).show()
                }
            }
        }
    }

    @Deprecated("Legacy ACTION_CREATE_SHORTCUT requires an Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_SHORTCUT_CODE) return
        val provider = pendingPicker
        pendingPicker = null
        if (resultCode != Activity.RESULT_OK) {
            toast("已取消选择快捷方式")
            return
        }
        if (provider == null) {
            toast("快捷方式来源已失效，请重新选择应用")
            return
        }
        val draft = runCatching {
            NativePickedShortcutStore.fromResult(provider.packageName, data, provider.label)
        }
        draft.onFailure {
            toast("无法导入此快捷方式：" + (it.message ?: "返回数据不受支持"))
        }.onSuccess { showShortcutSaveDialog(it) }
    }

    private fun clearShortcutDraft() {
        pendingShortcutDraft = null
        pendingShortcutRequestId = null
        pendingShortcutName = ""
        pendingShortcutWasSaving = false
        shortcutNameInput = null
        shortcutConfirmation = null
    }

    private fun showShortcutSaveDialog(draft: NativePickedShortcutStore.Draft,
                                      requestId: String = UUID.randomUUID().toString(),
                                      editedName: String = draft.label,
                                      wasSaving: Boolean = false) {
        pendingShortcutDraft = draft
        pendingShortcutRequestId = requestId
        pendingShortcutName = editedName
        pendingShortcutWasSaving = wasSaving
        val name = EditText(this).apply {
            hint = "快捷方式名称"
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            setText(editedName)
            setSingleLine(true)
            isEnabled = !wasSaving
            setPadding(dp(16), dp(8), dp(16), dp(8))
            selectAll()
        }
        val dialog = AlertDialog.Builder(this).setTitle("保存到 OmniFlow Search")
            .setMessage("该入口来自 " + draft.owner +
                "。仅保存到 Search 私有存储，不添加桌面图标。" +
                if (wasSaving) "\n上次保存已提交，结果待确认；点击核对使用原请求，不会重复新增。关闭不会撤销已提交的保存。"
                else "")
            .setView(name)
            .setPositiveButton(if (wasSaving) "核对并完成保存" else "保存", null)
            .setNegativeButton(if (wasSaving) "关闭" else "取消", null).create()
        shortcutConfirmation = dialog
        shortcutNameInput = name
        dialog.setOnDismissListener { if (!shortcutSaveInFlight) clearShortcutDraft() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val label = name.text.toString().trim()
                if (!NativePickedShortcutStore.validMetadata(label, draft.owner, draft.intentUri)) {
                    toast("请输入 1–80 个字符的快捷方式名称")
                    return@setOnClickListener
                }
                pendingShortcutName = label
                pendingShortcutWasSaving = true
                shortcutSaveInFlight = true
                name.isEnabled = false
                dialog.setCancelable(false)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                io.execute {
                    val result = runCatching {
                        NativePickedShortcutStore.add(applicationContext, draft, label, requestId)
                    }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        shortcutSaveInFlight = false
                        result.onSuccess {
                            clearShortcutDraft()
                            dialog.dismiss()
                            toast("已保存快捷方式：" + it.label)
                            reload()
                        }.onFailure {
                            dialog.setCancelable(true)
                            dialog.setMessage("保存结果未确认。重试使用同一请求，不会重复新增；关闭不会撤销已提交的保存。")
                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                                isEnabled = true
                                text = "关闭"
                            }
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            toast("保存失败：" + (it.message ?: "存储不可用"))
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showPickedShortcut(entry: NativePickedShortcutStore.Entry) {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(6), dp(4))
        }
        line.addView(TextView(this).apply {
            text = entry.label + "\n" + entry.owner
            textSize = 14f
            setTextColor(Color.rgb(23, 49, 44))
        }, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(miniButton("删除") {
            AlertDialog.Builder(this).setTitle("删除快捷方式？")
                .setMessage("仅从 Search 删除“" + entry.label + "”，不影响原应用或桌面。")
                .setPositiveButton("删除") { _, _ ->
                    io.execute {
                        val result = runCatching {
                            NativePickedShortcutStore.delete(applicationContext, entry.id)
                        }
                        ui.post {
                            if (isFinishing || isDestroyed) return@post
                            result.onFailure {
                                toast("删除失败：" + (it.message ?: "未知错误"))
                            }.onSuccess { reload() }
                        }
                    }
                }.setNegativeButton("取消", null).show()
        }, LinearLayout.LayoutParams(dp(72), dp(46)))
        rows.addView(line, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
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
                "activity" -> "应用 Activity · " + rule.packageName.orEmpty() +
                    "/" + rule.targetClass.orEmpty()
                "appSearch" -> "应用内部搜索（ACTION_SEARCH）· " +
                    rule.packageName.orEmpty() + "/" + rule.targetClass.orEmpty()
                "deepLink" -> "应用直达链接 · " + rule.packageName.orEmpty() +
                    " · " + rule.urlTemplate.take(100)
                else -> "网页来源 · " + rule.urlTemplate.take(140)
            }
            textSize = 12f
            setTextColor(Color.DKGRAY)
        })
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        toolbar.addView(miniButton("设为默认") { updatePrefs {
            p -> p.copy(defaultRuleId = rule.id)
        } }, LinearLayout.LayoutParams(0, dp(46), 1f))
        toolbar.addView(miniButton("编辑") {
            showEditor(rule, rule.actionType == "activity",
                rule.actionType == "deepLink", rule.actionType == "appSearch")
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

    private fun showEditor(existing: NativeRouteStore.Rule?, activityEntry: Boolean,
                           deepLinkEntry: Boolean = false, appSearchEntry: Boolean = false) {
        require(listOf(activityEntry, deepLinkEntry, appSearchEntry).count { it } <= 1)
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
        val template = if (!activityEntry && !appSearchEntry)
            field(if (deepLinkEntry) "App 直达链接，例如 myapp://scan"
                else "https://example.com/search?q={query}",
                existing?.urlTemplate ?: if (deepLinkEntry) ""
                    else "https://www.google.com/search?q={query}")
            else null
        val targetPackage = field("目标包名（指定 App 时填写）",
            existing?.packageName.orEmpty())
        val targetClass = if (activityEntry || appSearchEntry)
            field("公开 Activity 全限定类名", existing?.targetClass.orEmpty())
            else null
        val modeOptions = listOf("system", "specifiedApp", "internalBrowser")
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("系统浏览器", "指定 App", "OmniFlow Browser（可选）"))
            setSelection(if (activityEntry || deepLinkEntry || appSearchEntry) 1 else
                modeOptions.indexOf(existing?.mode ?: "system").coerceAtLeast(0))
            isEnabled = !activityEntry && !deepLinkEntry && !appSearchEntry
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
                    mode = if (activityEntry || deepLinkEntry || appSearchEntry) "specifiedApp"
                        else modeOptions[mode.selectedItemPosition],
                    actionType = when {
                        activityEntry -> "activity"
                        appSearchEntry -> "appSearch"
                        deepLinkEntry -> "deepLink"
                        else -> "url"
                    },
                    packageName = targetPackage.text.toString().trim().ifBlank { null },
                    targetClass = targetClass?.text?.toString()?.trim()?.ifBlank { null },
                    enabled = existing?.enabled ?: true,
                    iconKey = existing?.iconKey ?: when {
                        activityEntry || appSearchEntry -> "app"
                        deepLinkEntry -> "link"
                        else -> "globe"
                    }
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
