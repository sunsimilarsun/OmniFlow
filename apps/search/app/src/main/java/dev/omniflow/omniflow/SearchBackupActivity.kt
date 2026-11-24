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
import android.text.format.Formatter
import java.io.File
import java.text.DateFormat
import java.util.Date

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
    private var exactSections = emptySet<String>()
    private var preview: SearchBackupStore.Preview? = null
    private var page = 0
    private data class ExportFile(val file: File, val summary: String, val createdAt: Long) {
        fun discard() { file.delete() }
    }
    private var output: ExportFile? = null
    private var picker = 0
    private var queuedRead: Uri? = null
    private var queuedWrite: Uri? = null
    private var message = "备份保存你选择的配置、入口和图片。搜索历史单独选择。备份文件未加密。"
    private var modal: AlertDialog? = null
    private data class Retained(val data: SearchBackupStore.Bundle?, val output: ExportFile?, val picker: Int,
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
        bundle?.takeIf { "rules" in it.sections || "quickActions" in it.sections }?.let { incoming ->
            exactSections = emptySet()
            read({ SearchFactoryRestore.availableSections(applicationContext, incoming) }) { exactSections = it }
            return
        }
        render()
    }
    override fun onPause() {
        if (fileWriteInFlight) message = "已提交保存，请在所选位置核对备份文件。"
        if (importInFlight) message = "导入已明确提交；页面离开不会回滚正在写入的数据。请重新预览核对结果，不自动重试。"
        fileWriteInFlight = false; importInFlight = false
        resumed = false; epoch++; loader.cancel(); busy = false; preview = null
        modal?.dismiss(); modal = null
        super.onPause()
    }
    override fun onDestroy() {
        loader.close()
        if (!isChangingConfigurations) output?.discard()
        super.onDestroy()
    }
    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any = Retained(bundle, output, picker, queuedRead, queuedWrite)
    override fun onSaveInstanceState(out: Bundle) { out.putInt("picker", picker); super.onSaveInstanceState(out) }

    private fun <T> read(work: () -> T, abandon: (T) -> Unit = {}, done: (T) -> Unit) {
        if (!resumed || busy) return
        val token = ++epoch; busy = true; render()
        val accepted = loader.submit { current ->
            val result = runCatching(work)
            if (!current()) {
                result.onSuccess(abandon)
                return@submit
            }
            val posted = ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) {
                    result.onSuccess(abandon)
                    return@post
                }
                busy = false; fileWriteInFlight = false
                result.onSuccess(done).onFailure { message = it.message ?: "读取失败，未导入数据" }
                render()
            }
            if (!posted) result.onSuccess(abandon)
        }
        if (!accepted) { busy = false; message = "后台读取不可用，请重试"; render() }
    }
    private fun render() {
        if (!this::rows.isInitialized) return
        status.text = if (busy) "正在处理…" else message
        rows.removeAllViews()
        output?.let { draft ->
            rows.addView(label(draft.summary, 14f))
            rows.addView(button("选择位置并保存") { openPicker(WRITE) })
            rows.addView(button("取消导出") { draft.discard(); output = null; message = "已取消导出"; render() })
            return
        }
        rows.addView(button("选择分区并导出备份") { chooseExport() })
        rows.addView(button("打开 Search 备份包") { openPicker(READ) })
        rows.addView(button("待恢复的系统快捷入口") { showPendingSystemRefs() })
        val incoming = bundle ?: return
        rows.addView(label("Search ${incoming.appVersion} · ${DateFormat.getDateTimeInstance().format(Date(incoming.createdAt))}\n${imageSummary(incoming)}。选择分区预览后恢复。", 13f))
        val absent = SearchBackupStore.titles.filterKeys { it !in incoming.sections }.values
        if (absent.isNotEmpty()) rows.addView(label("本次未导出：" + absent.joinToString("、"), 13f))
        incoming.sections.keys.forEach { section ->
            rows.addView(label("${SearchBackupStore.titles.getValue(section)} · ${incoming.count(section)} 项", 16f))
            rows.addView(button("预览：新增，冲突保留本机") { makePreview(section, SearchImportPolicy.Mode.KEEP_CURRENT) })
            if (section != "history") rows.addView(button("预览：新增并替换冲突项") { makePreview(section, SearchImportPolicy.Mode.REPLACE_CONFLICTS) })
            if (section in exactSections) rows.addView(button("预览：按备份原样恢复清单与顺序") {
                preview = null; page = 0
                read({ runCatching { SearchFactoryRestore.preview(applicationContext, incoming, section) } }) { result ->
                    result.onSuccess { preview = it; message = "请核对备份清单及将移除的出厂项。" }
                        .onFailure { exactSections -= section; message = it.message ?: "请重新生成合并预览" }
                }
            })
        }
        val selected = preview ?: return
        val counts = SearchImportPolicy.Change.values().associateWith { change -> selected.rows.count { it.change == change } }
        rows.addView(label("${SearchBackupStore.titles[selected.section]}：新增${counts[SearchImportPolicy.Change.ADD]} / 相同${counts[SearchImportPolicy.Change.SAME]} / 冲突${counts[SearchImportPolicy.Change.CONFLICT]}", 15f))
        rows.addView(label(selected.note, 13f))
        if (selected.expected is SearchFactoryRestore.State) rows.addView(label("将移除 ${counts[SearchImportPolicy.Change.REMOVE]} 个出厂项", 13f))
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
    private fun showPendingSystemRefs() {
        read({ NativeSystemShortcutStore.restoreSnapshot(applicationContext) }) { snapshot ->
            val pending = snapshot.pending
            if (pending.isEmpty()) {
                message = "没有待恢复的系统快捷入口"
            } else {
                modal?.dismiss()
                modal = AlertDialog.Builder(this).setTitle("待恢复的系统快捷入口（${pending.size}）")
                    .setItems(pending.map { "${it.label}\n${it.owner} / ${it.id}" }.toTypedArray()) { _, i ->
                        val ref = pending[i]
                        modal = AlertDialog.Builder(this).setTitle(ref.label)
                            .setMessage("${ref.owner} / ${ref.id}\n安装目标应用、启用应用搜索并取得快捷方式访问资格后可重新验证。")
                            .setPositiveButton("重新验证") { _, _ -> retryRefs(snapshot, listOf(ref)) }
                            .setNeutralButton("移除待恢复项") { _, _ -> confirmedWrite {
                                NativeSystemShortcutStore.discardPending(applicationContext, snapshot, ref)
                                "已移除待恢复项：${ref.label}"
                            } }
                            .setNegativeButton("取消", null).show()
                    }
                    .setPositiveButton("全部重新验证") { _, _ -> retryRefs(snapshot, pending) }
                    .setNegativeButton("关闭", null).show()
            }
        }
    }
    private fun retryRefs(snapshot: SearchSystemRefSnapshot, selected: List<NativeSystemShortcutStore.Ref>) = confirmedWrite {
        val result = NativeSystemShortcutStore.importReferences(applicationContext, snapshot, selected, SearchImportPolicy.Mode.KEEP_CURRENT)
        val firstReason = result.unavailable.values.firstOrNull()?.let { "。$it" }.orEmpty()
        "本次已恢复 ${selected.size - result.unavailable.size} 项，仍待恢复 ${result.snapshot.pending.size} 项$firstReason"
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
            .setMessage("${SearchBackupStore.titles[selected.section]}\n模式：${when {
                selected.expected is SearchFactoryRestore.State -> "按备份原样恢复清单与顺序"
                selected.mode == SearchImportPolicy.Mode.KEEP_CURRENT -> "冲突保留本机"
                else -> "替换冲突项"
            }}\n${selected.note}\n不会恢复系统权限或执行外部入口。")
            .setPositiveButton("确认导入") { _, _ -> applyPreview(selected) }
            .setNegativeButton("取消", null).show()
    }
    private fun applyPreview(selected: SearchBackupStore.Preview) {
        if (!resumed || busy || preview !== selected) return
        confirmedWrite {
            SearchBackupStore.apply(applicationContext, selected)
            if (selected.section == "systemRefs") {
                val count = NativeSystemShortcutStore.restoreSnapshot(applicationContext).pending.size
                "系统快捷入口已保存，当前待恢复 $count 项"
            } else "此分区写入完成；其他分区未修改。再次导入需重新预览。"
        }
    }
    private fun confirmedWrite(work: () -> String) {
        if (!resumed || busy) return
        val token = ++epoch; busy = true; importInFlight = true; render()
        val incoming = bundle
        // This explicitly confirmed write is not cancelled mid-commit on pause/rotation.
        // UI callbacks still expire. Retry always requires a fresh preview/CAS.
        val job = SearchAsyncWorker.submit {
            val result = runCatching(work)
            val exactAvailable = incoming?.let { SearchFactoryRestore.availableSections(applicationContext, it) }.orEmpty()
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false; importInFlight = false; preview = null
                exactSections = exactAvailable
                message = result.fold({ it },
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
            .setPositiveButton("预览导出内容") { _, _ ->
                val selected = keys.filterIndexed { i, _ -> checked[i] }.toSet()
                if (selected.isEmpty()) { message = "未选择导出分区"; render() }
                else read({ prepareExport(selected) }, ExportFile::discard) { draft ->
                    bundle = null; preview = null; output = draft; message = "确认要保存的内容"
                }
            }.setNegativeButton("取消", null).show()
    }
    private fun prepareExport(selected: Set<String>): ExportFile {
        val directory = File(cacheDir, "search-backup-drafts")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建备份临时目录" }
        val staleBefore = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.filter { it.isFile && it.name.startsWith("export-") && it.lastModified() < staleBefore }
            ?.forEach { it.delete() }
        val snapshot = SearchBackupStore.snapshot(applicationContext, selected)
        val file = File.createTempFile("export-", ".zip", directory)
        try {
            file.outputStream().buffered().use { SearchBackupStore.writeArchive(snapshot, it) }
            val report = selected.joinToString("\n") { "${SearchBackupStore.titles.getValue(it)} · ${snapshot.count(it)} 项" }
            val size = Formatter.formatFileSize(this, file.length())
            return ExportFile(file, "$report\n${imageSummary(snapshot)}\n备份包大小 $size", snapshot.createdAt)
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }
    private fun openPicker(code: Int) {
        if (!resumed || busy || picker != 0) return
        preview = null; picker = code
        val intent = Intent(if (code == READ) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(if (code == READ) "*/*" else "application/zip")
        if (code == WRITE) intent.putExtra(Intent.EXTRA_TITLE, "OmniFlow_Search_${output?.createdAt}.zip")
        runCatching { startActivityForResult(intent, code) }.onFailure {
            picker = 0; message = "系统文件选择器不可用，请重试"; render()
        }
    }
    @Deprecated("Standalone native Activity result handling")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request !in setOf(READ, WRITE) || picker != request) return
        picker = 0
        val uri = runCatching { data?.data }.getOrNull()
        if (result != RESULT_OK || uri?.scheme != "content") {
            message = "未选择有效的文件位置"; if (resumed) render(); return
        }
        if (request == READ) queuedRead = uri else queuedWrite = uri
        if (resumed) {
            if (request == READ) { queuedRead = null; importFile(uri) }
            else { queuedWrite = null; exportFile(uri) }
        }
    }
    private fun importFile(uri: Uri) {
        bundle = null; preview = null; exactSections = emptySet()
        read({
            val imported = contentResolver.openInputStream(uri)?.use {
                SearchBackupStore.decode(it, cacheDir)
            }
                ?: error("无法读取所选文件")
            imported to SearchFactoryRestore.availableSections(applicationContext, imported)
        }) { (data, fresh) ->
            bundle = data; exactSections = fresh; message = "文件已校验，只生成内存预览；未导入任何数据。"
        }
    }
    private fun exportFile(uri: Uri) {
        val raw = output; output = null
        if (raw == null) { message = "导出快照已失效，请重新导出；未填充所选文件"; render(); return }
        val resolver = applicationContext.contentResolver
        val token = ++epoch
        busy = true; fileWriteInFlight = true; render()
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                raw.file.inputStream().use { input ->
                    val target = resolver.openOutputStream(uri, "wt") ?: error("无法打开写入位置")
                    target.use { input.copyTo(it) }
                }
            }
            raw.discard()
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                busy = false; fileWriteInFlight = false
                message = result.fold({ "已保存 Search 备份包。" }, {
                    "保存未完成：${it.message ?: "写入失败"}。所选文件可能不完整，请重新导出。"
                })
                render()
            }
        }
        if (job == null) {
            busy = false; fileWriteInFlight = false; output = raw
            message = "后台繁忙，请重新选择保存位置"; render()
        }
    }
    private fun imageSummary(data: SearchBackupStore.Bundle): String {
        val bytes = data.assets.values.sumOf { it.size.toLong() }
        return "图片 ${data.assets.size} 张（${Formatter.formatFileSize(this, bytes)}）"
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
