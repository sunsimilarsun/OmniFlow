package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.*
import android.view.View
import android.view.ViewGroup
import org.json.JSONArray
import java.util.UUID
import java.util.concurrent.Future

/** Explicit editor. Parsing and import previews never dispatch an action. */
class SearchAdvancedActionsActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var name: EditText
    private lateinit var alias: EditText
    private lateinit var enabled: CheckBox
    private lateinit var kind: Spinner
    private lateinit var action: EditText
    private lateinit var data: EditText
    private lateinit var mime: EditText
    private lateinit var pkg: EditText
    private lateinit var component: EditText
    private lateinit var categories: EditText
    private lateinit var flags: EditText
    private lateinit var extras: EditText
    private lateinit var raw: EditText
    private lateinit var shell: EditText
    private lateinit var root: CheckBox
    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var importText: EditText
    private var activeDialog: AlertDialog? = null
    private var importEpoch = 0L
    private var pendingPreview: Pair<List<NativeRouteStore.Rule>, SearchAdvancedActionImport.Preview>? = null
    private var expected: NativeRouteStore.Rule? = null
    private var ready = false
    private var resumed = false
    private var testEpoch = 0L
    private var testJob: Future<*>? = null
    private var newId = "advanced_${UUID.randomUUID()}"
    private var pendingSave: NativeRouteStore.Rule? = null
    private data class EditorDraft(val values: List<String>, val expected: NativeRouteStore.Rule?, val id: String,
                                   val enabled: Boolean, val kind: Int, val root: Boolean, val ready: Boolean,
                                   val pendingSave: NativeRouteStore.Rule?)
    private fun fields() = listOf(name, alias, action, data, mime, pkg, component, categories, flags, extras, raw, shell, query, importText)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = OmniPalette.current(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 20, 24, 32); isSaveFromParentEnabled = false }
        val scroll = ScrollView(this).apply { addView(body) }
        setContentView(scroll)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                android.view.WindowInsets.CONSUMED
            }
        }
        SearchGlassPageWindow(this) { OmniPalette.current(this) }.attach()
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        label("高级启动入口", 22f)
        label("Intent 保留明确字段；Shell 仅支持单次 am start。预览与导入不会执行。普通身份不能获得 ADB 权限，Root 必须由你单独选择。")
        name = field("入口名称")
        alias = field("别名（可空，英文/数字/_/-）")
        enabled = CheckBox(this).apply { text = "启用入口"; isChecked = true; setTextColor(palette.text); body.addView(this) }
        kind = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@SearchAdvancedActionsActivity, android.R.layout.simple_spinner_dropdown_item, listOf("高级 Intent", "Shell 启动")) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = super.getView(position, convertView, parent).also { (it as TextView).setTextColor(palette.text) }
            }; body.addView(this)
        }
        val intentStart = body.childCount
        action = field("Action", "android.intent.action.VIEW")
        data = field("Data URI（可含 {query}）")
        mime = field("MIME（可空）")
        pkg = field("Package（可空）")
        component = field("Component：包名/类名（可空）")
        categories = field("Categories（每行一个，可空）", multiline = true)
        flags = field("Flags（十进制或 0x 十六进制）", "0")
        extras = field("Typed Extras JSON 数组：key/type/value；value 一律用字符串", "[]", true)
        label("支持 string/boolean/byte/char/double/float/int/long/short/null；字符串 Extra 可含 {query}。未支持的字段会明确拒绝。")
        raw = field("粘贴原始 Intent URI", multiline = true)
        button("读取剪贴板到原始 URI") { checked {
            val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            require(clip != null && clip.itemCount > 0 && clip.getItemAt(0).text != null) { "剪贴板不是文本；请手动粘贴" }
            require(clip.getItemAt(0).text.length <= 16384) { "剪贴板文本过长" }
            raw.setText(clip.getItemAt(0).text.toString())
        } }
        button("解析 Intent 并填入字段") { checked { fillIntent(SearchAdvancedIntentPolicy.parseRaw(raw.text.toString())); kind.setSelection(0); showDraft() } }
        val intentViews = (intentStart until body.childCount).map(body::getChildAt)
        val shellStart = body.childCount
        shell = field("Shell 命令：am start -n 包名/类名", multiline = true)
        root = CheckBox(this).apply { text = "以 Root 执行此 Shell 入口（不自动降级或提权）"; setTextColor(palette.text); body.addView(this) }
        label("支持 -n/-a/-d/-t/-p/-c/-f/--user/-W、--es/--esn/--ez/--ei/--el/--ef；不执行管道、重定向、脚本或命令替换。Shell 只接受固定参数。")
        val shellViews = (shellStart until body.childCount).map(body::getChildAt)
        kind.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                intentViews.forEach { it.visibility = if (position == 0) View.VISIBLE else View.GONE }
                shellViews.forEach { it.visibility = if (position == 1) View.VISIBLE else View.GONE }
            }
        }
        query = field("仅本次测试的关键词（不会保存）")
        status = label("正在读取入口…")
        button("校验并预览") { checked { showDraft() } }
        button("测试：启动所配置的目标") { checked { testDraft() } }
        button("保存入口") { checked { saveDraft() } }
        label("导入预览", 20f)
        importText = field("粘贴Search规则JSON或SearchEVO v3配置", multiline = true)
        button("预览粘贴内容") { previewImport(importText.text.toString()) }
        button("选择JSON文件预览") { checked { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "application/json"; addCategory(Intent.CATEGORY_OPENABLE) }, 701) } }
        button("返回") { finish() }
        val retained = lastNonConfigurationInstance as? EditorDraft
        if (retained != null && (retained.ready || retained.pendingSave != null)) {
            newId = retained.id; expected = retained.expected; ready = retained.ready
            fields().zip(retained.values).forEach { (field, value) -> field.setText(value) }
            enabled.isChecked = retained.enabled; kind.setSelection(retained.kind); root.isChecked = retained.root
            if (retained.pendingSave != null) recoverSave(retained.pendingSave)
            else status.text = "已恢复本次编辑草稿；保存仍会核对原入口。"
        } else {
            if (retained != null) newId = retained.id
            load()
            if (savedInstanceState != null && retained == null) status.text = "进程已重建；敏感编辑草稿不持久化，请重新填写。"
        }
    }
    private fun label(value: String, size: Float = 14f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(OmniPalette.current(this@SearchAdvancedActionsActivity).text); setPadding(0, 8, 0, 8); body.addView(this)
    }
    private fun field(hintText: String, value: String = "", multiline: Boolean = false) = EditText(this).apply {
        hint = hintText; setText(value); isSingleLine = !multiline; isSaveEnabled = false; if (multiline) minLines = 2
        val limit = when {
            hintText.startsWith("粘贴Search") -> SearchImportPolicy.MAX_BYTES
            hintText.startsWith("Typed Extras") -> 1024 * 1024
            hintText.startsWith("Shell 命令") -> SearchShellLaunchPolicy.MAX_COMMAND_TEXT
            else -> 16384
        }
        filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        OmniNativeUi.styleGlassInput(this@SearchAdvancedActionsActivity, this, OmniPalette.current(this@SearchAdvancedActionsActivity))
        body.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    private fun button(title: String, click: () -> Unit) = Button(this).apply { text = title; OmniNativeUi.styleGlassButton(this@SearchAdvancedActionsActivity, this, OmniPalette.current(this@SearchAdvancedActionsActivity)); setOnClickListener { click() }; body.addView(this) }
    private fun checked(block: () -> Unit) { runCatching(block).onFailure { status.text = it.message ?: "操作失败" } }
    private fun load() {
        val id = intent.getStringExtra("rule_id")
        if (id == null) { ready = true; status.text = "填写字段后预览；保存不会执行。"; return }
        val work = SearchAsyncWorker.submit {
            val result = runCatching { NativeRouteStore.loadAll(applicationContext).firstOrNull { it.id == id }
                ?.also { require(it.advancedAction) { "此入口应使用普通规则编辑器" } } ?: error("入口已删除") }
            runOnUiThread { if (!isFinishing && !isDestroyed) result.onSuccess { rule ->
                expected = rule; name.setText(rule.name); alias.setText(rule.alias); enabled.isChecked = rule.enabled
                rule.advancedIntent?.let { fillIntent(it); kind.setSelection(0) }
                rule.shellLaunch?.let { shell.setText(SearchShellLaunchPolicy.display(it)); root.isChecked = it.root; kind.setSelection(1) }
                ready = true; status.text = "已载入；保存时会核对入口是否被其他页面修改。"
            }.onFailure { status.text = it.message } }
        }
        if (work == null) status.text = "后台队列繁忙，请返回后重试"
    }
    private fun optional(field: EditText) = field.text.toString().takeIf(String::isNotBlank)
    private fun intentSpec(): SearchAdvancedIntentSpec {
        val rows = JSONArray(extras.text.toString())
        require(rows.length() <= 32) { "Extra 超过32个" }
        return SearchAdvancedIntentSpec(optional(action), optional(data), optional(mime), optional(pkg), optional(component),
            categories.text.toString().lineSequence().map(String::trim).filter(String::isNotEmpty).toList(),
            SearchShellLaunchPolicy.parseFlags(flags.text.toString().ifBlank { "0" }),
            (0 until rows.length()).map { index -> val row = rows.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("key", "type", "value")) { "Extra 只允许 key/type/value" }
                SearchIntentExtra(row.get("key") as? String ?: error("key 必须为文本"), row.get("type") as? String ?: error("type 必须为文本"), row.get("value") as? String ?: error("value 必须为文本"))
            }).also(SearchAdvancedIntentPolicy::validate)
    }
    private fun fillIntent(spec: SearchAdvancedIntentSpec) {
        action.setText(spec.action.orEmpty()); data.setText(spec.data.orEmpty()); mime.setText(spec.mimeType.orEmpty())
        pkg.setText(spec.packageName.orEmpty()); component.setText(spec.component.orEmpty())
        categories.setText(spec.categories.joinToString("\n")); flags.setText("0x" + spec.flags.toUInt().toString(16))
        extras.setText(SearchAdvancedIntentPolicy.encode(spec).getJSONArray("extras").toString(2))
    }
    private fun draft(): NativeRouteStore.Rule {
        require(ready) { "入口尚未读取完成" }
        val intentValue = if (kind.selectedItemPosition == 0) intentSpec() else null
        val shellValue = if (kind.selectedItemPosition == 1) SearchShellLaunchPolicy.parse(shell.text.toString(), root.isChecked) else null
        val owner = intentValue?.let(SearchAdvancedIntentPolicy::owner) ?: shellValue?.let(SearchShellLaunchPolicy::owner)
        val base = expected ?: NativeRouteStore.Rule(newId, "", "", "", "system", iconKey = "app", showInDock = false)
        return base.copy(name = name.text.toString().trim(), alias = alias.text.toString().trim(), urlTemplate = "",
            mode = if (owner == null) "system" else "specifiedApp", actionType = if (intentValue != null) "intent" else "shell", packageName = owner,
            targetClass = intentValue?.component?.let(android.content.ComponentName::unflattenFromString)?.className, enabled = enabled.isChecked,
            entryType = "", intentAction = "", queryKey = "query", advancedIntent = intentValue, shellLaunch = shellValue)
            .also { NativeRouteStore.validateAll(listOf(it)) }
    }
    private fun showDraft() { status.text = NativeRouteStore.encode(listOf(draft())) }
    private fun testDraft() {
        val value = draft(); require(value.enabled) { "请先勾选启用再测试" }
        val resolved = NativeRouteStore.resolve(query.text.toString(), value, listOf(value), honorAlias = false)
        val dialog = AlertDialog.Builder(this).setTitle("执行测试启动？").setMessage("${value.name}\n${if (value.shellLaunch?.root == true) "以 Root 运行单次 am start" else "使用当前应用身份启动"}\n此操作会尝试打开目标；返回成功不代表目标功能已完成。")
            .setNegativeButton("取消", null).setPositiveButton("启动") { _, _ ->
                testJob?.cancel(true); val epoch = ++testEpoch
                checked { testJob = NativeRouteDispatch.executeAdvancedInSession(this, resolved,
                    { resumed && epoch == testEpoch && !isFinishing && !isDestroyed }) { result ->
                    if (epoch == testEpoch && !isFinishing && !isDestroyed) status.text = result.fold({ it }, { it.message ?: "启动失败" })
                } }
            }.create()
        activeDialog?.dismiss(); activeDialog = dialog; dialog.show()
    }
    private fun previewImport(text: String) {
        val epoch = ++importEpoch; status.text = "正在解析导入预览…"
        val work = SearchAsyncWorker.submit {
            val result = runCatching {
                val before = NativeRouteStore.loadAll(applicationContext)
                val browsers by lazy {
                    val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                    try {
                        packageManager.queryIntentActivities(webIntent, PackageManager.GET_RESOLVED_FILTER)
                            .filter { it.filter?.countDataAuthorities() == 0 }
                            .mapNotNull { it.activityInfo?.packageName }.toSet()
                    } catch (_: SecurityException) { emptySet() }
                }
                before to SearchAdvancedActionImport.preview(text, before) { it in browsers }
            }
            runOnUiThread { if (epoch == importEpoch && !isFinishing && !isDestroyed) result.onSuccess { pair ->
                if (resumed) showImport(pair.first, pair.second) else pendingPreview = pair
            }.onFailure { status.text = it.message } }
        }
        if (work == null) status.text = "后台队列繁忙，请重试"
    }
    private fun showImport(before: List<NativeRouteStore.Rule>, preview: SearchAdvancedActionImport.Preview) {
        status.text = preview.notes.joinToString("\n")
        val selected = BooleanArray(preview.rows.size)
        val labels = preview.rows.map { row -> "${row.name} · ${row.source}\n" +
            (row.reason ?: (if (row.rule?.enabled == true) "可导入（启用）" else "可导入（停用，核对后启用）")) +
            row.notes.joinToString(separator = "\n", prefix = if (row.notes.isEmpty()) "" else "\n") }.toTypedArray()
        val dialog = AlertDialog.Builder(this).setTitle("逐项选择；不执行入口")
            .setMultiChoiceItems(labels, selected) { whichDialog, index, checked ->
                if (preview.rows[index].rule == null) { selected[index] = false; (whichDialog as AlertDialog).listView.setItemChecked(index, false) }
                else selected[index] = checked
            }.setNegativeButton("取消", null).setPositiveButton("导入所选", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { checked {
            val values = preview.rows.indices.filter { selected[it] }.map { requireNotNull(preview.rows[it].rule) }
            val merged = SearchAdvancedActionImport.merge(before, values)
            dialog.dismiss(); val epoch = ++importEpoch
            val work = SearchAsyncWorker.submit {
                val result = runCatching { NativeRouteStore.update(applicationContext) { latest ->
                    SearchImportPolicy.requireUnchanged(before, latest)
                    OmniUiPreferences.update(applicationContext) { prefs ->
                        val effective = SearchSourcePolicy.defaultId(prefs.defaultRuleId, latest.map { SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled) })
                        prefs.copy(defaultRuleId = SearchProductPolicy.preservedDefault(prefs.defaultRuleId, effective))
                    }
                    merged
                } }
                runOnUiThread { if (epoch == importEpoch && !isFinishing && !isDestroyed) status.text = result.fold({ "已导入${values.size}项；没有执行入口。SearchEVO转换项需核对后启用。" }, { it.message ?: "导入失败" }) }
            }
            if (work == null) status.text = "后台队列繁忙；未导入，请重新预览"
        } } }
        activeDialog?.dismiss(); activeDialog = dialog; dialog.show()
    }
    @Deprecated("Android legacy Activity result API retained for this native page")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 701 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val epoch = ++importEpoch; status.text = "正在读取所选文件…"
        val task = SearchAsyncWorker.submit {
            val result = runCatching { contentResolver.openInputStream(uri)?.use { SearchImportPolicy.readUtf8(it) } ?: error("无法读取文件") }
            runOnUiThread { if (epoch == importEpoch && !isFinishing && !isDestroyed) result.onSuccess(::previewImport).onFailure { status.text = it.message } }
        }
        if (task == null) status.text = "后台队列繁忙，请重试"
    }
    private fun saveDraft() {
        val value = draft(); val before = expected; ready = false; pendingSave = value; status.text = "正在保存…"
        val task = SearchAsyncWorker.submit {
            val result = runCatching { SearchEntryPresentation.replace(applicationContext, before, value) }
            runOnUiThread { if (!isFinishing && !isDestroyed) {
                ready = true; pendingSave = null; result.onSuccess { expected = value; status.text = "已保存；没有执行入口。" }.onFailure { status.text = it.message }
            } }
        }
        if (task == null) { ready = true; pendingSave = null; status.text = "后台队列繁忙，请重试" }
    }
    private fun recoverSave(value: NativeRouteStore.Rule) {
        ready = false; pendingSave = value; status.text = "已恢复草稿，正在核对旋转前的保存结果…"
        // The same serial lane puts this read after the already submitted save. Adopt the new CAS
        // baseline only if it equals our exact pending value, never an unrelated external edit.
        val job = SearchAsyncWorker.submit {
            val result = runCatching { NativeRouteStore.loadAll(applicationContext).firstOrNull { it.id == value.id } }
            runOnUiThread { if (!isFinishing && !isDestroyed) result.onSuccess { actual ->
                if (actual == value) expected = value
                ready = true; pendingSave = null
                status.text = if (actual == value) "旋转前的保存已完成，草稿已恢复；没有执行入口。"
                    else "草稿已恢复；未确认上次保存成功，仍按原入口进行修改冲突检查。"
            }.onFailure { status.text = "保存状态暂时无法核对，请重新打开此入口；原数据未覆盖。" } }
        }
        if (job == null) status.text = "后台队列繁忙，保存状态未核对；请重新打开此入口。"
    }
    override fun onResume() { super.onResume(); resumed = true; pendingPreview?.let { pendingPreview = null; showImport(it.first, it.second) } }
    override fun onPause() { resumed = false; testEpoch++; testJob?.cancel(true); testJob = null; activeDialog?.dismiss(); activeDialog = null; super.onPause() }
    @Deprecated("Retained in memory only; no private Intent/URI is written to saved instance state")
    override fun onRetainNonConfigurationInstance(): Any = EditorDraft(fields().map { it.text.toString() }, expected, newId,
        enabled.isChecked, kind.selectedItemPosition, root.isChecked, ready, pendingSave)
}
