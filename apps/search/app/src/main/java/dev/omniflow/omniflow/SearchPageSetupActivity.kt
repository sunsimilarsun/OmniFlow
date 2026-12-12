package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID

class SearchPageSetupActivity : Activity() {
    companion object {
        fun intent(context: Context, ruleId: String? = null) =
            Intent(context, SearchPageSetupActivity::class.java).putExtra("rule_id", ruleId)
    }

    private val loader = SearchLoadCoordinator("search-page-setup")
    private val palette by lazy { OmniPalette.current(this) }
    private lateinit var body: LinearLayout
    private lateinit var details: LinearLayout
    private lateinit var app: TextView
    private lateinit var summary: TextView
    private lateinit var note: TextView
    private lateinit var sample: EditText
    private val fields = linkedMapOf<String, EditText>()
    private var owner = ""
    private var original: NativeRouteStore.Rule? = null
    private var newId = UUID.randomUUID().toString()
    private var capture: SearchPageControlCapture? = null
    private var recording = false
    private var busy = false
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        state?.getString("newId")?.let { newId = it }
        body = column().apply { setPadding(dp(16), dp(12), dp(16), dp(32)); isFocusableInTouchMode = true }
        val scroll = ScrollView(this).apply { addView(body); setBackgroundColor(palette.screen) }
        setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                insets
            }
        }
        SearchGlassPageWindow(this) { palette }.attach()
        val id = intent.getStringExtra("rule_id")
        if (id == null) buildForm(state) else {
            note = label(body, "正在读取搜索规则")
            runWork({
                val rule = NativeRouteStore.loadAll(applicationContext).firstOrNull { it.id == id }
                require(rule != null && rule.manualSearchPage) { "此搜索页规则已更改或删除" }
                rule
            }) { rule ->
                original = rule
                val unchanged = state?.getString("originalRule") == NativeRouteStore.encode(listOf(rule))
                buildForm(if (unchanged) state else null)
                if (state?.containsKey("fields") == true && !unchanged) status("规则已更新，已重新载入当前配置")
            }
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = OmniNativeUi.dp(this, value)
    private fun label(parent: LinearLayout, value: String, size: Float = 15f) =
        OmniNativeUi.label(this, value, size, palette.text).apply {
            setPadding(0, dp(8), 0, dp(4)); parent.addView(this)
        }

    private fun button(parent: LinearLayout, title: String, action: () -> Unit) {
        parent.addView(Button(this).apply {
            text = title
            isAllCaps = false
            OmniNativeUi.styleGlassButton(this@SearchPageSetupActivity, this, palette)
            setOnClickListener { if (!busy) action() }
        })
    }

    private fun input(parent: LinearLayout, title: String, value: String): EditText {
        label(parent, title)
        return EditText(this).apply {
            contentDescription = title
            setSingleLine(); setText(value); setTextColor(palette.text)
            parent.addView(this)
        }
    }

    private fun buildForm(state: Bundle?) {
        body.removeAllViews()
        val rule = original
        val fill = rule?.searchPageFill ?: SearchPageFillSpec()
        owner = state?.getString("owner") ?: rule?.packageName.orEmpty()
        label(body, "配置应用搜索框", 23f)
        app = label(body, "")
        if (rule == null) button(body, "选择已安装应用", ::pickApp)
        val values = state?.getBundle("fields")
        fun field(parent: LinearLayout, key: String, title: String, value: String) {
            fields[key] = input(parent, title, values?.getString(key) ?: value)
        }
        field(body, "name", "搜索来源名称", rule?.name.orEmpty())
        button(body, "指认搜索框") { requestCapture(editor = true) }
        button(body, "指认主页搜索按钮（可选）") { requestCapture(editor = false) }
        summary = label(body, "")
        details = column()
        button(body, "查看或手动编辑匹配条件") {
            details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            refreshSummary()
        }
        body.addView(details)
        field(details, "page", "搜索页 Activity", rule?.targetClass.orEmpty())
        field(details, "editorId", "搜索框控件 ID", fill.editorId)
        field(details, "editorHint", "搜索框提示文字", fill.editorHint)
        field(details, "marker", "页面标记（静态文字或控件 ID）", fill.marker)
        fields.getValue("marker").hint = "多个页面共用 Activity 时，填入搜索页独有的标记"
        field(details, "home", "主页 Activity", fill.homeClass)
        field(details, "buttonId", "主页搜索按钮 ID", fill.buttonId)
        field(details, "buttonLabel", "主页搜索按钮文字", fill.buttonLabel)
        details.visibility = if (state?.getBoolean("expanded") == true) View.VISIBLE else View.GONE
        sample = input(body, "试运行关键词", "周末天气")
        button(body, "试运行填词", ::tryRule)
        button(body, "保存搜索来源", ::save)
        if (rule?.searchPageFill != null) button(body, "移除自定义匹配条件") {
            show(AlertDialog.Builder(this).setMessage("移除这条规则的自定义条件，保留搜索来源？")
                .setNegativeButton("取消", null).setPositiveButton("移除") { _, _ ->
                    persist(rule.copy(searchPageFill = null), rule)
                }.create())
        }
        button(body, "取消") { finish() }
        note = label(body, "")
        refreshSummary()
    }

    private fun value(key: String) = fields.getValue(key).text.toString().trim()
    private fun set(key: String, value: String) = fields.getValue(key).setText(value)

    private fun refreshSummary() {
        app.text = owner.ifEmpty { "尚未选择应用" }
        summary.text = listOfNotNull(
            value("page").takeIf { it.isNotEmpty() }?.let { "搜索页　" + it },
            listOf(value("editorId"), value("editorHint")).filter { it.isNotEmpty() }.joinToString(" · ")
                .takeIf { it.isNotEmpty() }?.let { "搜索框　" + it },
            value("marker").takeIf { it.isNotEmpty() }?.let { "页面标记　" + it },
            value("home").takeIf { it.isNotEmpty() }?.let { "主页入口　" + value("buttonLabel").ifEmpty { value("buttonId") } }
        ).joinToString("\n")
        summary.visibility = if (summary.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun pickApp() = runWork({
        SearchEntryCatalog.visibleLaunchers(applicationContext).distinctBy { it.packageName }
    }) { apps ->
        if (apps.isEmpty()) { status("系统未返回可启动的应用"); return@runWork }
        val panel = column()
        val filter = input(panel, "按名称或包名筛选", "")
        val list = ListView(this)
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(320)))
        val names = apps.associateBy { it.title + "\n" + it.packageName }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names.keys.toMutableList())
        list.adapter = adapter
        filter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val term = s?.toString().orEmpty().trim()
                adapter.clear()
                adapter.addAll(names.keys.filter { it.contains(term, ignoreCase = true) })
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        val picker = AlertDialog.Builder(this).setTitle("选择应用").setView(panel)
            .setNegativeButton("取消", null).create()
        list.setOnItemClickListener { _, _, position, _ ->
            val chosen = names[adapter.getItem(position)] ?: return@setOnItemClickListener
            if (owner != chosen.packageName) {
                owner = chosen.packageName.orEmpty()
                fields.values.forEach { it.setText("") }; set("name", chosen.title)
                refreshSummary()
            }
            picker.dismiss()
        }
        show(picker)
    }

    private fun requestCapture(editor: Boolean) {
        if (owner.isEmpty()) { status("请先选择应用"); return }
        val target = if (editor) "进入搜索页，点一下要填写的搜索框" else "在主页点一下搜索按钮"
        show(AlertDialog.Builder(this).setTitle(if (editor) "指认搜索框" else "指认主页搜索按钮")
            .setMessage("打开应用后，$target，然后从最近任务回到 Search 设置选择控件。此次指认在 60 秒后结束。")
            .setNegativeButton("取消", null).setPositiveButton("打开应用") { _, _ -> beginCapture(editor) }.create())
    }

    @Suppress("DEPRECATION")
    private fun beginCapture(editor: Boolean) {
        val pkg = owner
        val session = SearchPageControlCapture(pkg, editor) { candidate ->
            try {
                packageManager.getActivityInfo(ComponentName(pkg, candidate), 0).packageName == pkg
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) { false }
        }
        val connected = MessagingSearchAccessibilityService.startRecording(pkg, session::observe) {
            if (capture === session) recording = false
        }
        if (!connected) { askAccessibility(); return }
        capture = session
        recording = true
        try {
            val page = value("page")
            if (editor && page.isNotEmpty()) {
                val name = if (page.startsWith(".")) pkg + page else page
                try {
                    startActivity(Intent(Intent.ACTION_MAIN).setClassName(pkg, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                } catch (_: ActivityNotFoundException) {
                    // The user can reach the page from the launcher.
                } catch (_: SecurityException) {
                    // Internal activities are reachable only through the target's own navigation.
                }
            }
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            require(launch?.component?.packageName == pkg) { "系统未提供该应用的启动入口" }
            startActivity(launch)
        } catch (error: RuntimeException) {
            endRecording(); capture = null; status(error.message ?: "打开应用失败")
        }
    }

    private fun endRecording() {
        if (recording) MessagingSearchAccessibilityService.stopRecording()
        recording = false
    }

    override fun onResume() {
        super.onResume()
        val session = capture ?: return
        endRecording()
        capture = null
        val choices = session.choices.toList()
        if (choices.isEmpty()) {
            status("没有识别到可保存的控件。可重新指认，或手动填写页面及匹配条件。")
            return
        }
        val items = choices.map { it.page.substringAfterLast('.') + "\n" +
            listOf(it.id, it.clue).filter { text -> text.isNotEmpty() }.joinToString(" · ") }
        show(AlertDialog.Builder(this).setTitle(if (session.editor) "选定搜索框" else "选定主页搜索按钮")
            .setItems(items.toTypedArray()) { _, index ->
                val chosen = choices[index]
                if (session.editor) {
                    if (value("page") != chosen.page) set("marker", "")
                    set("page", chosen.page); set("editorId", chosen.id); set("editorHint", chosen.clue)
                } else {
                    set("home", chosen.page); set("buttonId", chosen.id); set("buttonLabel", chosen.clue)
                }
                refreshSummary(); status("已选定。可用试运行关键词验证。")
            }.setNegativeButton("取消", null).create())
    }

    private fun askAccessibility() {
        show(AlertDialog.Builder(this).setTitle("开启搜索填词")
            .setMessage("在系统无障碍设置中开启 OmniFlow Search 的搜索填词服务，返回后再点一次。")
            .setNegativeButton("取消", null).setPositiveButton("打开无障碍设置") { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .onFailure { status("无法打开系统无障碍设置") }
            }.create())
    }

    private fun draft(): NativeRouteStore.Rule {
        require(owner.isNotEmpty()) { "请先选择应用" }
        require(value("page").isNotEmpty()) { "请先指认搜索框或填写搜索页 Activity" }
        val spec = SearchPageFillSpec(editorId = value("editorId"), editorHint = value("editorHint"),
            marker = value("marker"), homeClass = value("home"),
            buttonId = value("buttonId"), buttonLabel = value("buttonLabel"))
        val base = original ?: NativeRouteStore.Rule(id = newId, name = "", alias = "", urlTemplate = "",
            mode = "specifiedApp", actionType = "app_search", packageName = owner, iconKey = "app", entryType = "search_page")
        return base.copy(name = value("name"), targetClass = value("page"), searchPageFill = spec).also {
            NativeRouteStore.validateAll(listOf(it))
        }
    }

    private fun tryRule() {
        runCatching {
            val rule = draft()
            val query = NativeRouteStore.resolve(sample.text.toString(), rule, listOf(rule), honorAlias = false).query
            require(query.isNotEmpty()) { "请填写试运行关键词" }
            if (!MessagingSearchAccessibilityService.isConnected) { askAccessibility(); return }
            val target = requireNotNull(MessagingSearchTarget.forRule(rule)) { "搜索页配置无效" }
            MessagingSearchAccessibilityService.open(this, target, query)
            status("请核对关键词是否出现在目标搜索框，再返回保存。")
        }.onFailure { status(it.message ?: "无法启动试运行") }
    }

    private fun save() {
        val rule = runCatching { draft() }.getOrElse { status(it.message ?: "请核对匹配条件"); return }
        original?.let { persist(rule, it); return }
        runWork({
            NativeRouteStore.loadAll(applicationContext).filter { samePage(it, rule) }
        }) { matches ->
            if (matches.isEmpty()) persist(rule, null) else {
                show(AlertDialog.Builder(this).setTitle("选择要更新的已有搜索来源")
                    .setItems(matches.map { it.name }.toTypedArray()) { _, index ->
                        val chosen = matches[index]
                        persist(chosen.copy(searchPageFill = rule.searchPageFill), chosen)
                    }.setNegativeButton("取消", null).create())
            }
        }
    }

    private fun samePage(left: NativeRouteStore.Rule, right: NativeRouteStore.Rule): Boolean {
        fun expanded(rule: NativeRouteStore.Rule): String =
            rule.targetClass.orEmpty().let { if (it.startsWith(".")) rule.packageName.orEmpty() + it else it }
        return left.manualSearchPage && left.packageName == right.packageName && expanded(left) == expanded(right)
    }

    private fun persist(rule: NativeRouteStore.Rule, expected: NativeRouteStore.Rule?) {
        runWork({
            NativeRouteStore.update(applicationContext) { current ->
                val existing = current.firstOrNull { it.id == rule.id }
                require(existing == expected) { "规则已变更，请返回后重新配置" }
                if (expected == null) require(current.none { samePage(it, rule) }) { "刚刚新增了同一搜索页，请再次点保存并选择要更新的来源" }
                if (existing == null) current + rule else current.map { if (it.id == rule.id) rule else it }
            }
        }) {
            Toast.makeText(this, "搜索来源已保存", Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK); finish()
        }
    }

    private fun status(text: String) { note.text = text; note.announceForAccessibility(text) }

    private fun show(next: AlertDialog) {
        if (isDestroyed || isFinishing) return
        dialog?.dismiss()
        dialog = next
        next.setOnDismissListener { if (dialog === next) dialog = null }
        next.show()
    }

    private fun <T> runWork(work: () -> T, onSuccess: (T) -> Unit) {
        if (busy) return
        busy = true
        loader.submit { current ->
            val result = runCatching(work)
            runOnUiThread {
                if (isDestroyed || isFinishing || !current()) return@runOnUiThread
                busy = false
                result.onSuccess(onSuccess).onFailure { status(it.message ?: "操作失败") }
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (fields.isEmpty()) return
        out.putString("newId", newId); out.putString("owner", owner)
        original?.let { out.putString("originalRule", NativeRouteStore.encode(listOf(it))) }
        out.putBoolean("expanded", details.visibility == View.VISIBLE)
        out.putBundle("fields", Bundle().apply { fields.forEach { (key, field) -> putString(key, field.text.toString()) } })
    }

    override fun onDestroy() {
        endRecording()
        capture = null
        dialog?.dismiss()
        loader.close()
        super.onDestroy()
    }
}
