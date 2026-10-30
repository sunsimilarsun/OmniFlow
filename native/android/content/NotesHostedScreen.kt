package dev.omniflow.modules

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.DocumentsFailure
import dev.omniflow.omniflow.content.DocumentsWorkspace
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native Core 13 screen delegate. All views are Android framework widgets:
 * a signed ZIP cannot attach Flutter AOT, new activities or module R resources.
 * Every SAF operation runs on a private serial worker, never on the UI thread.
 */
internal class NotesHostedScreen(
    host: ModuleHostActivity,
    private val route: String
) : HostedModuleScreen(host) {
    companion object {
        const val EXTRA_NOTE_ID = "omniflow.notes.itemId"
        private const val PICK_TREE = 6001
        private const val PICK_MARKDOWN = 6002
        private const val PAGE_SIZE = 10
    }

    private data class EditRequest(
        val id: String, val createdAt: Long, val revision: Long?,
        val head: String?, val stamp: Long, val title: String,
        val body: String, val tags: List<String>
    )

    private val worker = Executors.newSingleThreadExecutor { action ->
        Thread(action, "omniflow-notes-host").apply { isDaemon = true }
    }
    private var destroyed = false
    private var busy = false
    private var externalLaunched = false
    private lateinit var status: TextView
    private lateinit var panel: LinearLayout
    private var searchField: EditText? = null
    private var listRows: LinearLayout? = null
    private var nextPage: Button? = null
    private var pageCursor: String? = null
    private var nextCursor: String? = null
    private var appliedQuery = ""
    private var showRemoved = false
    private var currentId: String? = host.intent.getStringExtra(EXTRA_NOTE_ID)
    private var createdAt = System.currentTimeMillis()
    private var revision: Long? = null
    private var commitSha: String? = null
    private var latest: Map<String, Any?>? = null
    private var titleField: EditText? = null
    private var tagsField: EditText? = null
    private var bodyField: EditText? = null
    private var pending: EditRequest? = null
    private var forkId: String? = null
    private var forkTime: Long = 0L

    private fun store() = DocumentsWorkspace(host.applicationContext)
    private fun message(text: String) { status.text = text }
    private fun label(text: String, size: Float = 16f): TextView = TextView(host).apply {
        this.text = text
        textSize = size
        setPadding(12, 12, 12, 12)
        setTextIsSelectable(true)
    }
    private fun button(text: String, action: () -> Unit): Button =
        Button(host).apply { this.text = text; setOnClickListener { action() } }
    private fun edit(hint: String, body: Boolean = false): EditText = EditText(host).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or
            (if (body) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (body) minLines = 10
    }
    private fun add(value: View) { panel.addView(value) }
    private fun navigate(target: String, id: String? = null) {
        val outgoing = ModuleHostActivity.intentFor(host, "notes", target)
        if (id != null) outgoing.putExtra(EXTRA_NOTE_ID, id)
        host.startActivity(outgoing)
    }
    private fun confirm(title: String, detail: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(host).setTitle(title).setMessage(detail)
            .setNegativeButton("取消", null)
            .setPositiveButton(yes) { _, _ -> action() }.show()
    }
    private fun failureCode(error: Exception): String = when (error) {
        is DocumentsFailure -> error.code
        is ContentRejected -> error.code
        is SecurityException -> "PERMISSION_REVOKED"
        is IllegalArgumentException -> "INVALID_INPUT_OR_NOTE"
        else -> "NOTES_IO_UNAVAILABLE"
    }
    private fun <T> io(label: String, work: () -> T, onSuccess: (T) -> Unit,
                       onFailure: ((String) -> Unit)? = null) {
        if (destroyed || busy) return
        busy = true
        message(label)
        worker.execute {
            val outcome = try { Result.success(work()) }
                catch (error: Exception) { Result.failure<T>(error) }
            host.runOnUiThread {
                if (destroyed || host.isFinishing || host.isDestroyed) return@runOnUiThread
                busy = false
                outcome.fold(onSuccess, { error ->
                    val code = failureCode(error as Exception)
                    message("操作未完成：" + code + "。请核对授权目录及文件状态。")
                    onFailure?.invoke(code)
                })
            }
        }
    }
    private fun checkedReceipt(value: Map<String, Any?>, id: String): Pair<Long, String> {
        val rev = (value["revision"] as? Number)?.toLong()
            ?: throw DocumentsFailure("PRIMARY_RECEIPT_INVALID")
        val hash = value["commitSha256"] as? String
            ?: throw DocumentsFailure("PRIMARY_RECEIPT_INVALID")
        if (value["state"] != "file_primary" || value["authority"] != "file" ||
            value["itemId"] != id || rev < 1L ||
            !Regex("[0-9a-f]{64}").matches(hash)) {
            throw DocumentsFailure("PRIMARY_RECEIPT_INVALID")
        }
        return rev to hash
    }
    private fun updatedTime(record: Map<String, Any?>): Long {
        val meta = record["metadata"] as? Map<*, *>
        val previous = (meta?.get("updatedAt") as? Number)?.toLong() ?: 0L
        return maxOf(System.currentTimeMillis(), previous + 1L)
    }

    override fun onCreate(state: Bundle?) {
        currentId = state?.getString("notes.id") ?: currentId
        createdAt = state?.getLong("notes.createdAt", createdAt) ?: createdAt
        revision = state?.getLong("notes.revision", 0L)?.takeIf { it > 0L }
        commitSha = state?.getString("notes.head")
        forkId = state?.getString("notes.forkId")
        forkTime = state?.getLong("notes.forkTime", 0L) ?: 0L
        pageCursor = state?.getString("notes.cursor")
        appliedQuery = state?.getString("notes.query") ?: ""
        showRemoved = state?.getBoolean("notes.showRemoved", false) ?: false
        if (state?.getBoolean("notes.pending") == true) {
            pending = EditRequest(
                state.getString("notes.pendingId") ?: currentId.orEmpty(),
                state.getLong("notes.pendingCreated"),
                state.getLong("notes.pendingRevision", 0L).takeIf { it > 0L },
                state.getString("notes.pendingHead"),
                state.getLong("notes.pendingStamp"),
                state.getString("notes.pendingTitle").orEmpty(),
                state.getString("notes.pendingBody").orEmpty(),
                state.getStringArrayList("notes.pendingTags")?.toList() ?: emptyList()
            )
        }
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        root.addView(label("文件笔记 · " + route, 20f))
        status = label("从用户授权的 Markdown 目录读取；未安装其他模块也可以使用。", 13f)
        root.addView(status)
        val scroll = ScrollView(host)
        panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 6, 14, 20)
        }
        scroll.addView(panel)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        when (route) {
            "library" -> showLibrary()
            "editor" -> showEditor(state)
            "reader", "content" -> showReader()
            else -> { message("NOTES_ROUTE_UNSUPPORTED"); finish() }
        }
    }

    private fun showLibrary() {
        add(button("授权 / 更换文件目录") { chooseTree() })
        add(button("导入系统 Markdown 文件") { chooseMarkdown() })
        add(button("新建 Markdown 笔记") { navigate("editor") })
        add(button("切换显示已移除笔记（可恢复）") {
            showRemoved = !showRemoved
            pageCursor = null
            loadPage()
        })
        add(button("备份 Notes/Fresh（ZIP）") { backup() })
        add(button("从空目录恢复备份（ZIP）") { restore() })
        add(label("中文关键字按原文匹配；搜索分批执行，未扫描完不代表没有结果。", 13f))
        searchField = edit("标题、正文或标签关键词").also {
            it.setSingleLine(true)
            it.setText(appliedQuery)
            add(it)
        }
        add(button("搜索 / 刷新") {
            appliedQuery = searchField?.text?.toString()?.trim().orEmpty()
            pageCursor = null
            loadPage()
        })
        listRows = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        add(listRows!!)
        nextPage = button("下一页") {
            pageCursor = nextCursor
            loadPage()
        }.also { it.visibility = View.GONE; add(it) }
        loadPage()
    }

    private fun loadPage() {
        val query = appliedQuery
        val cursor = pageCursor
        io("正在核验本页 Markdown 文件…", {
            if (query.isEmpty()) store().listPrimaryNotes(cursor, PAGE_SIZE)
            else store().searchPrimaryNotes(query, cursor, PAGE_SIZE)
        }, { page ->
            val found = page["items"] as? List<*> ?: emptyList<Any>()
            val rows = listRows ?: return@io
            rows.removeAllViews()
            var displayed = 0
            for (item in found) {
                val row = item as? Map<*, *> ?: continue
                if ((row["archived"] == true) != showRemoved) continue
                val id = row["itemId"] as? String ?: continue
                displayed++
                val title = row["title"] as? String ?: "(无标题)"
                val suffix = if (row["archived"] == true) "（回收站 / 归档）" else ""
                rows.addView(button(title + suffix) { navigate("reader", id) })
                val snippet = row["snippet"] as? String
                if (!snippet.isNullOrEmpty()) rows.addView(label(snippet, 13f))
                rows.addView(button("编辑：" + title) { navigate("editor", id) })
            }
            nextCursor = page["nextCursor"] as? String
            nextPage?.visibility = if (nextCursor == null) View.GONE else View.VISIBLE
            val scanned = (page["scannedThisPage"] as? Number)?.toInt()
            message("本页显示 " + displayed + " 条" +
                (if (scanned == null) "" else "，核验 " + scanned + " 条") +
                (if (nextCursor == null) "；本轮已扫描完成" else "；还有后续页"))
        })
    }

    private fun showEditor(state: Bundle?) {
        add(button("返回笔记列表") { navigate("library") })
        titleField = edit("标题").also { add(it) }
        tagsField = edit("标签：用逗号分隔").also { add(it) }
        bodyField = edit("Markdown 正文", body = true).also { add(it) }
        add(button("保存到授权 Markdown 文件") { saveEditor() })
        add(button("查看已保存版本") {
            currentId?.let { navigate("reader", it) }
        })
        if (state?.getBoolean("notes.hasDraft") == true) {
            titleField?.setText(state.getString("notes.title").orEmpty())
            tagsField?.setText(state.getString("notes.tags").orEmpty())
            bodyField?.setText(state.getString("notes.body").orEmpty())
            message("草稿已从页面状态恢复。保存仍检查文件版本与回执。")
            val existingId = currentId
            if (existingId != null && revision != null) {
                io("核验已保存版本；不会覆盖恢复的草稿…", {
                    store().readPrimaryNote(existingId)
                }, { record ->
                    latest = record
                    message("当前文件已核验，草稿仍保留。保存会检查原修订与提交 SHA。")
                })
            }
        } else if (currentId != null) {
            io("读取并校验原笔记…", {
                store().readPrimaryNote(currentId!!)
            }, { record ->
                acceptLoaded(record, fillEditor = true)
                message("已核验文件版本，可以修改。")
            })
        } else {
            currentId = UUID.randomUUID().toString()
            message("新笔记身份已生成。保存失败时保留身份，重试不会重复创建。")
        }
    }

    private fun acceptLoaded(record: Map<String, Any?>, fillEditor: Boolean) {
        latest = record
        val id = record["itemId"] as? String ?: return
        currentId = id
        revision = (record["revision"] as? Number)?.toLong()
        commitSha = record["commitSha256"] as? String
        if (fillEditor) {
            titleField?.setText(record["title"] as? String ?: "")
            bodyField?.setText(record["body"] as? String ?: "")
            val tags = (record["metadata"] as? Map<*, *>)?.get("tags") as? List<*>
            tagsField?.setText(tags?.joinToString("，").orEmpty())
        }
    }

    private fun saveEditor() {
        val id = currentId ?: return
        val title = titleField?.text?.toString().orEmpty()
        val body = bodyField?.text?.toString().orEmpty()
        val tags = tagsField?.text?.toString().orEmpty().split(',', '，')
            .map { it.trim() }.filter { it.isNotEmpty() }
        val request = pending ?: EditRequest(
            id, createdAt, revision, commitSha,
            maxOf(System.currentTimeMillis(),
                ((latest?.get("metadata") as? Map<*, *>)?.get("updatedAt") as? Number)
                    ?.toLong()?.plus(1L) ?: 0L),
            title, body, tags
        ).also { pending = it }
        // On uncertain writes, retries always reuse the original immutable request.
        io("正在保存并校验完整 SHA 与提交标记…", {
            val result = if (request.revision == null) {
                store().createPrimaryNote(request.id, request.createdAt,
                    request.title, request.body, request.tags)
            } else {
                store().updatePrimaryNote(request.id, request.revision,
                    request.head ?: throw DocumentsFailure("PRIMARY_NO_BASE"),
                    request.stamp, request.title, request.body, request.tags, null)
            }
            val verified = checkedReceipt(result, request.id)
            val current = store().readPrimaryNote(request.id)
            if ((current["revision"] as? Number)?.toLong() != verified.first ||
                current["commitSha256"] != verified.second) {
                throw DocumentsFailure("PRIMARY_READBACK_CONFLICT")
            }
            Triple(result, verified, current)
        }, { (receipt, verified, current) ->
            latest = current
            revision = verified.first
            commitSha = verified.second
            pending = null
            message("已持久保存至文件；身份：" + receipt["itemId"] +
                "；修订：" + verified.first + "；提交 SHA：" + verified.second)
        }, { code ->
            if (code == "PRIMARY_REVISION_CONFLICT" ||
                code == "PRIMARY_NOTE_ALREADY_EXISTS") showEditConflict(request)
            else message("保存未确认：" + code +
                "。重试会使用同一笔记身份、时间和原始内容；不要另建相同稿件。")
        })
    }

    private fun showEditConflict(request: EditRequest) {
        // The user explicitly pressed Save. Preserve the rejected draft under
        // an independent immutable file identity *before* showing a comparison.
        // This avoids losing both versions if the dialog is dismissed.
        val independentId = forkId ?: UUID.randomUUID().toString().also { forkId = it }
        if (forkTime == 0L) forkTime = System.currentTimeMillis()
        io("当前文件版本有变化；正在独立保全未覆盖的草稿…", {
            val result = store().createPrimaryNote(independentId, forkTime,
                request.title + "（冲突副本）", request.body, request.tags)
            checkedReceipt(result, independentId)
        }, { verified ->
            pending = null
            message("冲突草稿已作为独立文件保全；ID：" + independentId +
                "，修订 " + verified.first + "，SHA：" + verified.second)
            io("正在读取原版本供比较…", {
                store().readPrimaryNote(request.id)
            }, { remote ->
                val current = remote["body"] as? String ?: ""
                AlertDialog.Builder(host)
                    .setTitle("两个 Markdown 版本已独立保留")
                    .setMessage("原文件（节选）：\n" + current.take(700) +
                        "\n\n冲突副本（节选）：\n" + request.body.take(700) +
                        "\n\n不会覆盖原文件；可分别打开后手工整理。")
                    .setNegativeButton("保留两版", null)
                    .setNeutralButton("查看原版本") { _, _ ->
                        navigate("reader", request.id)
                    }
                    .setPositiveButton("查看冲突副本") { _, _ ->
                        navigate("reader", independentId)
                    }.show()
            }, { code ->
                message("冲突副本已保存；原文件核验失败：" + code +
                    "。副本 ID：" + independentId + "，可从列表打开。")
            })
        }, { code ->
            message("冲突副本未确认保存：" + code +
                "。原文件没有被覆盖；请保留编辑器并按相同身份重试。")
        })
    }

    private fun showReader() {
        add(button("返回笔记列表") { navigate("library") })
        val id = currentId
        if (id == null) {
            message("缺少笔记身份。请从笔记列表打开。")
            return
        }
        add(button("编辑") { navigate("editor", id) })
        add(button("外部 Markdown 编辑器") { openExternal(id) })
        add(button("检查外部文件变化") { checkExternal(id) })
        add(button("移至回收站 / 恢复（保留 Markdown 历史）") { toggleArchived(id) })
        add(label("文件是业务权威。此阅读页不执行 Markdown/HTML 脚本。", 13f))
        refreshReader(id)
    }

    private fun refreshReader(id: String) {
        io("正在核验文件 Hash 和版本链…", {
            store().readPrimaryNote(id)
        }, { record ->
            acceptLoaded(record, fillEditor = false)
            // Preserve the page's controls; replace only the generated content area.
            while (panel.childCount > 6) panel.removeViewAt(6)
            val title = record["title"] as? String ?: "(无标题)"
            val text = record["body"] as? String ?: ""
            add(label(title, 20f))
            if (route == "content") {
                add(label("文件身份：" + id + "\n修订：" + revision +
                    "\n提交 SHA：" + commitSha +
                    "\n元数据：" + (record["metadata"] ?: ""), 13f))
            }
            add(label(text))
            message("已从授权的 Markdown 文件核验读取；修订 " + revision)
        })
    }

    private fun toggleArchived(id: String) {
        val record = latest ?: return
        val meta = record["metadata"] as? Map<*, *> ?: return
        val archived = meta["archivedAt"] != null
        confirm("确认" + (if (archived) "恢复笔记" else "删除到回收站") + "？",
            "此版本是可恢复的软删除：只新增可校验的归档修订，不物理清除 Markdown 或历史版本。", "确认") {
            io("正在写入归档修订…", {
                val tags = (meta["tags"] as? List<*>)
                    ?.map { it as? String ?: "" } ?: emptyList()
                val result = store().updatePrimaryNote(
                    id, (record["revision"] as Number).toLong(),
                    record["commitSha256"] as String, updatedTime(record),
                    record["title"] as String, record["body"] as String, tags,
                    !archived
                )
                checkedReceipt(result, id)
            }, {
                refreshReader(id)
            })
        }
    }

    private fun openExternal(id: String) {
        io("正在创建或校验外部编辑工作副本…", {
            store().openExternalPrimaryNote(id)
        }, { result ->
            val raw = result["contentUri"] as? String
            if (raw.isNullOrBlank()) { message("PRIMARY_EXTERNAL_MISSING"); return@io }
            val uri = Uri.parse(raw)
            val edit = Intent(Intent.ACTION_EDIT).apply {
                setDataAndType(uri, "text/markdown")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                clipData = ClipData.newUri(host.contentResolver, "Markdown note", uri)
            }
            try {
                host.startActivity(Intent.createChooser(edit, "选择 Markdown 编辑器"))
                externalLaunched = true
                message("外部编辑仅修改工作副本。返回后需核对差异并确认导入。")
            } catch (_: Exception) {
                message("EXTERNAL_EDITOR_UNAVAILABLE：没有可用的 Markdown 编辑器。")
            }
        })
    }

    private fun checkExternal(id: String) {
        io("正在比较外部工作副本与已提交版本…", {
            store().inspectExternalPrimaryNote(id)
        }, { result ->
            if (result["requiresUserReview"] != true) {
                message("外部工作副本与当前已提交正文相同。")
                return@io
            }
            val remote = result["currentBody"] as? String ?: ""
            val external = result["externalBody"] as? String ?: ""
            AlertDialog.Builder(host)
                .setTitle("外部 Markdown 有更改")
                .setMessage("已提交版本（节选）：\n" + remote.take(700) +
                    "\n\n外部编辑版本（节选）：\n" + external.take(700) +
                    "\n\n导入会生成新修订，原始版本与工作副本保留。")
                .setNegativeButton("保留两版，暂不导入", null)
                .setPositiveButton("确认导入新修订") { _, _ ->
                    io("正在校验外部 Hash 并导入…", {
                        val record = store().readPrimaryNote(id)
                        val resultImport = store().importExternalPrimaryNote(
                            id,
                            (result["revision"] as Number).toLong(),
                            result["commitSha256"] as String,
                            result["externalSha256"] as String,
                            updatedTime(record), true)
                        checkedReceipt(resultImport, id)
                    }, {
                        refreshReader(id)
                    }, { code ->
                        message("导入未完成：" + code +
                            "。外部工作副本和原笔记均保留；请重新比较。")
                    })
                }.show()
        })
    }

    override fun onResume() {
        if (externalLaunched) {
            externalLaunched = false
            currentId?.let { checkExternal(it) }
        }
    }

    private fun chooseTree() {
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        try { startActivityForResult(request, PICK_TREE) }
        catch (_: Exception) { message("PICKER_UNAVAILABLE") }
    }
    private fun chooseMarkdown() {
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivityForResult(request, PICK_MARKDOWN) }
        catch (_: Exception) { message("PICKER_UNAVAILABLE") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data?.data == null) {
            message("已取消文件选择；未修改原文件。")
            return
        }
        val uri = data.data ?: return
        if (requestCode == PICK_TREE) {
            io("正在验证 SAF 目录授权…", {
                store().adoptTree(uri, data.flags)
            }, {
                message("目录已授权。现在可以创建和读取文件笔记。")
                if (route == "library") loadPage()
            })
        } else if (requestCode == PICK_MARKDOWN) {
            io("正在限量读取选中的 Markdown 文件…", {
                val buffer = ByteArrayOutputStream()
                host.contentResolver.openInputStream(uri)?.use { stream ->
                    val chunk = ByteArray(8192)
                    while (true) {
                        val read = stream.read(chunk)
                        if (read < 0) break
                        if (buffer.size() + read > 2 * 1024 * 1024)
                            throw DocumentsFailure("CONTENT_TOO_LARGE_OR_INVALID")
                        buffer.write(chunk, 0, read)
                    }
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(buffer.toByteArray())).toString()
            }, { text ->
                confirm("导入为新 Markdown 笔记？",
                    "预览（不执行 HTML/脚本）：\n" + text.take(900) +
                        "\n\n导入后使用 Notes/Fresh 中的新文件身份；原文件不会被修改。",
                    "确认导入") {
                    val id = UUID.randomUUID().toString()
                    val stamp = System.currentTimeMillis()
                    io("正在持久保存导入的 Markdown…", {
                        val receipt = store().createPrimaryNote(
                            id, stamp, "导入的 Markdown", text, emptyList())
                        checkedReceipt(receipt, id)
                    }, { receipt ->
                        message("导入已保存，文件 ID：" + id +
                            "；修订：" + receipt.first + "；SHA：" + receipt.second)
                        if (route == "library") loadPage()
                    })
                }
            })
        }
    }

    private fun backup() {
        confirm("确认备份文件笔记？",
            "仅导出已核验的 Notes/Fresh Markdown 版本与标记；如果外部副本有未导入更改，备份将拒绝执行。",
            "创建 ZIP") {
            io("正在生成并读回校验 ZIP…", {
                store().exportFreshNotesBackup(true).also { receipt ->
                    if (receipt["state"] != "fresh_backup_exported" ||
                        receipt["readBackVerified"] != true)
                        throw DocumentsFailure("FRESH_BACKUP_RECEIPT_INVALID")
                }
            }, { receipt ->
                message("ZIP 已保存：" + receipt["backupName"] +
                    "；文件：" + receipt["fileCount"] +
                    "；SHA-256：" + receipt["archiveSha256"])
            })
        }
    }

    private fun restore() {
        io("正在校验目录内的备份 ZIP…", {
            store().listFreshNotesBackups()
        }, { response ->
            val backups = (response["items"] as? List<*>).orEmpty()
                .mapNotNull { it as? Map<*, *> }
                .filter { it["state"] == "verified" }
            if (backups.isEmpty()) {
                message("未找到通过校验的 Notes/Fresh 备份；先复制 ZIP 到授权目录的 Backups。")
                return@io
            }
            val labels = backups.map { it["backupName"].toString() }.toTypedArray()
            AlertDialog.Builder(host).setTitle("选择恢复 ZIP")
                .setItems(labels) { _, index ->
                    val row = backups[index]
                    val name = row["backupName"] as String
                    val sha = row["archiveSha256"] as String
                    confirm("隔离恢复：" + name,
                        "只能恢复至新的空 Notes/Fresh 目录。发现既有或冲突文件时拒绝覆盖；不会恢复凭据或其他模块状态。",
                        "确认恢复") {
                        io("正在逐文件恢复并读回校验…", {
                            store().restoreFreshNotesBackup(name, sha, true).also { receipt ->
                                if (receipt["state"] != "fresh_backup_restored_verified" ||
                                    receipt["readBackVerified"] != true)
                                    throw DocumentsFailure("FRESH_RESTORE_RECEIPT_INVALID")
                            }
                        }, { receipt ->
                            message("恢复已核验：" + receipt["noteCount"] +
                                " 条，ZIP SHA：" + receipt["archiveSha256"])
                            if (route == "library") loadPage()
                        })
                    }
                }.setNegativeButton("取消", null).show()
        })
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("notes.id", currentId)
        state.putLong("notes.createdAt", createdAt)
        state.putLong("notes.revision", revision ?: 0L)
        state.putString("notes.head", commitSha)
        state.putString("notes.forkId", forkId)
        state.putLong("notes.forkTime", forkTime)
        state.putString("notes.cursor", pageCursor)
        state.putString("notes.query", appliedQuery)
        state.putBoolean("notes.showRemoved", showRemoved)
        if (route == "editor") {
            state.putBoolean("notes.hasDraft", true)
            state.putString("notes.title", titleField?.text?.toString())
            state.putString("notes.tags", tagsField?.text?.toString())
            state.putString("notes.body", bodyField?.text?.toString())
        }
        pending?.let { request ->
            state.putBoolean("notes.pending", true)
            state.putString("notes.pendingId", request.id)
            state.putLong("notes.pendingCreated", request.createdAt)
            state.putLong("notes.pendingRevision", request.revision ?: 0L)
            state.putString("notes.pendingHead", request.head)
            state.putLong("notes.pendingStamp", request.stamp)
            state.putString("notes.pendingTitle", request.title)
            state.putString("notes.pendingBody", request.body)
            state.putStringArrayList("notes.pendingTags", ArrayList(request.tags))
        }
    }

    override fun onDestroy() {
        destroyed = true
        worker.shutdownNow()
    }
}
