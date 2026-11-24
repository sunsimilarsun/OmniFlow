package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.WindowInsets
import android.widget.*

/** System document picker, in-memory previews, and one explicit store write per confirmation. */
class SearchBackupActivity : Activity() {
    companion object { private const val READ = 3270; private const val WRITE = 3271 }
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-backup-io")
    private lateinit var rows: LinearLayout
    private lateinit var status: TextView
    private var resumed = false
    private var busy = false
    private var fileWriteInFlight = false
    private var importInFlight = false
    private var epoch = 0L
    private var bundle: SearchBackupStore.Bundle? = null
    private var preview: SearchBackupStore.Preview? = null
    private var page = 0
    private var output: String? = null
    private var picker = 0
    private var queuedRead: Uri? = null
    private var queuedWrite: Uri? = null
    private var message = "完整备份包含来源规则、应用偏好、主题/默认来源/搜索范围、显示设置、图片与文字图标、静态/创建器/系统入口引用，以及可选历史。文件为明文，可能含个人参数；不导出权限、URI授权和固定回执。最大48MiB，图片总量32MiB。"
    private var modal: AlertDialog? = null
    private data class Retained(val data: SearchBackupStore.Bundle?, val output: String?, val picker: Int,
        val queuedRead: Uri?, val queuedWrite: Uri?)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val p = OmniPalette.current(this)
        OmniNativeUi.applySystemBarContrast(window, p.dark)
        val retained = lastNonConfigurationInstance as? Retained
        bundle = retained?.data; output = retained?.output
        picker = retained?.picker ?: state?.getInt("picker", 0) ?: 0
        queuedRead = retained?.queuedRead; queuedWrite = retained?.queuedWrite
        if (state != null && retained == null) message = "页面已重建。导入预览与导出数据不存入恢复Bundle；请重新选择文件，不会重放导入。"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        root.addView(label("备份与导入预览", 20f))
        status = label(message, 13f); root.addView(status)
        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(button("返回") { if (!busy) finish() })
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
        render()
    }
    override fun onResume() {
        super.onResume(); resumed = true
        queuedRead?.let { uri -> queuedRead = null; importFile(uri); return }
        queuedWrite?.let { uri -> queuedWrite = null; exportFile(uri); return }
        render()
    }
    override fun onPause() {
        if (fileWriteInFlight) message = "导出期间页面离开，输出文件可能未完整；请检查后重新导出。"
        if (importInFlight) message = "导入已明确提交；页面离开不会回滚正在写入的数据。请重新预览核对结果，不自动重试。"
        fileWriteInFlight = false; importInFlight = false
        resumed = false; epoch++; loader.cancel(); busy = false; preview = null
        modal?.dismiss(); modal = null
        super.onPause()
    }
    override fun onDestroy() { loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any = Retained(bundle, output, picker, queuedRead, queuedWrite)
    override fun onSaveInstanceState(out: Bundle) { out.putInt("picker", picker); super.onSaveInstanceState(out) }

    private fun <T> read(work: () -> T, done: (T) -> Unit) {
        if (!resumed || busy) return
        val token = ++epoch; busy = true; render()
        val accepted = loader.submit { current ->
            val result = runCatching(work)
            if (!current()) return@submit
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false; fileWriteInFlight = false
                result.onSuccess(done).onFailure { message = it.message ?: "读取失败，未导入数据" }
                render()
            }
        }
        if (!accepted) { busy = false; message = "后台读取不可用，请重试"; render() }
    }
    private fun render() {
        if (!this::rows.isInitialized) return
        status.text = if (busy) "正在处理…" else message
        rows.removeAllViews()
        rows.addView(button("选择分区并导出备份") { chooseExport() })
        rows.addView(button("选择备份或旧版规则 JSON") { openPicker(READ) })
        val incoming = bundle ?: return
        rows.addView(label("已读取 ${incoming.sections.size} 个分区及 ${incoming.assets.size} 张图片。请逐分区预览并确认：先恢复来源规则，再恢复外观；每次只写入选中分区及其图片，其他分区不会自动恢复。", 13f))
        incoming.sections.keys.forEach { section ->
            rows.addView(label(SearchBackupStore.titles.getValue(section), 16f))
            rows.addView(button("预览：新增，冲突保留本机") { makePreview(section, SearchImportPolicy.Mode.KEEP_CURRENT) })
            if (section != "history") rows.addView(button("预览：新增并替换冲突项") { makePreview(section, SearchImportPolicy.Mode.REPLACE_CONFLICTS) })
        }
        val selected = preview ?: return
        val counts = SearchImportPolicy.Change.values().associateWith { change -> selected.rows.count { it.change == change } }
        rows.addView(label("${SearchBackupStore.titles[selected.section]}：新增${counts[SearchImportPolicy.Change.ADD]} / 相同${counts[SearchImportPolicy.Change.SAME]} / 冲突${counts[SearchImportPolicy.Change.CONFLICT]}", 15f))
        rows.addView(label(selected.note, 13f))
        page = page.coerceIn(0, (selected.rows.size - 1).coerceAtLeast(0) / 10)
        selected.rows.drop(page * 10).take(10).forEach { detail ->
            rows.addView(button("${detail.change} · ${detail.key}") {
                modal?.dismiss()
                modal = AlertDialog.Builder(this).setTitle("导入前后对照")
                    .setMessage("本机：\n${detail.before}\n\n备份：\n${detail.after}")
                    .setPositiveButton("关闭", null).show()
            })
        }
        if (selected.rows.size > 10) {
            rows.addView(label("第${page + 1}/${(selected.rows.size + 9) / 10}页", 12f))
            rows.addView(button("上一页") { page--; render() }.apply { isEnabled = !busy && page > 0 })
            rows.addView(button("下一页") { page++; render() }.apply { isEnabled = !busy && (page + 1) * 10 < selected.rows.size })
        }
        if (selected.section == "history" && (selected.expected as? SearchHistoryStore.Snapshot)?.enabled == false) {
            rows.addView(button("打开历史设置（不会自动启用）") {
                startActivity(Intent(this, SearchPersonalActivity::class.java).putExtra("page", "history"))
            })
        }
        rows.addView(button("确认导入此分区") { confirmApply(selected) })
        rows.addView(button("取消此预览") { preview = null; render() })
    }
    private fun makePreview(section: String, mode: SearchImportPolicy.Mode) {
        val incoming = bundle ?: return
        preview = null; page = 0
        read({ SearchBackupStore.preview(applicationContext, incoming, section, mode) }) {
            preview = it; message = "仅生成预览，没有写入。请检查冲突详情与合并方式。"
        }
    }
    private fun confirmApply(selected: SearchBackupStore.Preview) {
        if (busy || !resumed || preview !== selected) return
        modal = AlertDialog.Builder(this).setTitle("确认写入当前分区？")
            .setMessage("${SearchBackupStore.titles[selected.section]}\n模式：${if (selected.mode == SearchImportPolicy.Mode.KEEP_CURRENT) "冲突保留本机" else "替换冲突项"}\n${selected.note}\n不会恢复系统权限或执行外部入口。")
            .setPositiveButton("确认导入") { _, _ -> applyPreview(selected) }
            .setNegativeButton("取消", null).show()
    }
    private fun applyPreview(selected: SearchBackupStore.Preview) {
        if (!resumed || busy || preview !== selected) return
        val token = ++epoch; busy = true; importInFlight = true; render()
        val context = applicationContext
        // This explicitly confirmed write is not cancelled mid-commit on pause/rotation.
        // UI callbacks still expire. Retry always requires a fresh preview/CAS.
        val job = SearchAsyncWorker.submit {
            val result = runCatching { SearchBackupStore.apply(context, selected) }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false; importInFlight = false; preview = null
                message = result.fold({ "此分区写入完成；其他分区未修改。再次导入需重新预览。" },
                    { "导入未确认：${it.message ?: it.javaClass.simpleName}。请重新读取核对，不自动重试或清空。" })
                render()
            }
        }
        if (job == null) { busy = false; importInFlight = false; message = "任务繁忙，未提交导入"; render() }
    }
    private fun chooseExport() {
        if (busy || !resumed || picker != 0) return
        val keys = SearchBackupStore.titles.keys.toList()
        val checked = BooleanArray(keys.size) { keys[it] != "history" }
        modal = AlertDialog.Builder(this).setTitle("选择导出范围（明文文件）")
            .setMultiChoiceItems(keys.map { SearchBackupStore.titles.getValue(it) }.toTypedArray(), checked) { _, i, selected -> checked[i] = selected }
            .setPositiveButton("生成并选择保存位置") { _, _ ->
                val selected = keys.filterIndexed { i, _ -> checked[i] }.toSet()
                if (selected.isEmpty()) { message = "未选择导出分区"; render() }
                else read({ SearchBackupStore.export(applicationContext, selected) }) { raw -> output = raw; openPicker(WRITE) }
            }.setNegativeButton("取消", null).show()
    }
    private fun openPicker(code: Int) {
        if (!resumed || busy || picker != 0) return
        preview = null; picker = code
        val intent = Intent(if (code == READ) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(if (code == READ) "*/*" else "application/json")
        if (code == WRITE) intent.putExtra(Intent.EXTRA_TITLE, "OmniFlow_Search_Backup_${System.currentTimeMillis()}.json")
        runCatching { startActivityForResult(intent, code) }.onFailure {
            picker = 0; output = null; message = "系统文件选择器不可用，未写入"; render()
        }
    }
    @Deprecated("Standalone native Activity result handling")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request !in setOf(READ, WRITE) || picker != request) return
        picker = 0
        val uri = runCatching { data?.data }.getOrNull()
        if (result != RESULT_OK || uri?.scheme != "content") {
            output = null; message = "已取消或文件URI无效；未导入"; if (resumed) render(); return
        }
        if (request == READ) queuedRead = uri else queuedWrite = uri
        if (resumed) {
            if (request == READ) { queuedRead = null; importFile(uri) }
            else { queuedWrite = null; exportFile(uri) }
        }
    }
    private fun importFile(uri: Uri) {
        bundle = null; preview = null
        read({
            contentResolver.openInputStream(uri)?.use {
                SearchBackupStore.decode(SearchImportPolicy.readUtf8(it, SearchImportPolicy.MAX_BACKUP_BYTES))
            }
                ?: error("无法读取所选文件")
        }) { bundle = it; message = "文件已校验，只生成内存预览；未导入任何数据。" }
    }
    private fun exportFile(uri: Uri) {
        val raw = output; output = null
        if (raw == null) { message = "导出快照已失效，请重新导出；未填充所选文件"; render(); return }
        fileWriteInFlight = true
        read({
            contentResolver.openOutputStream(uri, "w")?.use { it.write(raw.toByteArray(Charsets.UTF_8)); it.flush() }
                ?: error("无法写入所选文件；文件可能为空或未完整，请检查")
        }) { message = "输出流写入完成。请保管明文备份；未校验云端同步，不包含系统授权或固定回执。" }
    }
    private fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(OmniPalette.current(this@SearchBackupActivity).text)
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; isEnabled = !busy && picker == 0
        OmniNativeUi.styleGlassButton(this@SearchBackupActivity, this, OmniPalette.current(this@SearchBackupActivity))
        setOnClickListener { action() }
    }
    private fun dp(value: Int) = OmniNativeUi.dp(this, value)
}
