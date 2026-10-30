package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native ZIP-owned UI; no hot-loaded Dart AOT and no Activity subclass.
 * Routes stay behind Core's fixed ModuleHostActivity.
 */
internal class TodoHostedScreen(host: ModuleHostActivity, private val route: String) :
    HostedModuleScreen(host) {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-todo-zip-screen").apply { isDaemon = true }
    }
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    @Volatile private var closed = false
    private var selectedFilter = "pending"
    private var searchText = ""
    private var selectedList: String? = null
    private var requestedImport: Uri? = null

    private fun <T> task(work: () -> T, completed: (Result<T>) -> Unit = {}) {
        if (closed) return
        worker.execute {
            val outcome = runCatching(work)
            ui.post { if (!closed && !host.isDestroyed) completed(outcome) }
        }
    }
    private fun error(e: Throwable) =
        Toast.makeText(host, (e.message ?: "待办操作失败，请检查文件后重试").take(120), Toast.LENGTH_LONG).show()

    private fun execute(work: () -> Unit) = task(work) {
        it.onFailure(::error)
        if (it.isSuccess) render()
    }
    private fun label(value: String, size: Float = 17f): TextView = TextView(host).apply {
        text = value
        textSize = size
        setPadding(10, 12, 10, 12)
    }
    private fun button(value: String, clicked: () -> Unit): Button = Button(host).apply {
        text = value
        setOnClickListener { clicked() }
    }
    private fun field(value: String = "", hint: String = ""): EditText = EditText(host).apply {
        setText(value)
        this.hint = hint
        setSingleLine(true)
    }
    private fun navigate(page: String, id: String? = null, parentId: String? = null) {
        val intent = ModuleHostActivity.intentFor(host, "todo", page)
        if (id != null) intent.putExtra(TodoReminders.EXTRA_ITEM, id)
        if (parentId != null) intent.putExtra("dev.omniflow.todo.parentId", parentId)
        host.startActivity(intent)
    }

    override fun onCreate(state: Bundle?) {
        root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        val nav = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        for ((text, target) in listOf("清单" to "list", "详情" to "detail", "提醒" to "reminders")) {
            nav.addView(button(text) { if (route != target) navigate(target) })
        }
        root.addView(nav)
        val scroll = ScrollView(host)
        body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 12, 8, 12)
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
    }

    private fun render() {
        if (closed) return
        body.removeAllViews()
        when (route) {
            "list" -> showList()
            "detail" -> showDetail()
            "reminders" -> showReminders()
        }
    }

    private fun showList() {
        body.addView(label("待办事项", 23f))
        val query = field(searchText, "搜索标题、说明或标签")
        body.addView(query)
        val filterNames = listOf("未完成", "今天", "即将到期", "逾期", "重要", "已完成", "全部")
        val filterCodes = listOf("pending", "today", "upcoming", "overdue", "important", "completed", "all")
        val filters = Spinner(host)
        filters.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, filterNames)
        filters.setSelection(filterCodes.indexOf(selectedFilter).coerceAtLeast(0))
        body.addView(filters)
        val toolbar = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        toolbar.addView(button("查询") {
            searchText = query.text.toString()
            selectedFilter = filterCodes[filters.selectedItemPosition]
            render()
        })
        toolbar.addView(button("新建") { navigate("detail") })
        body.addView(toolbar)
        val fileTools = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        fileTools.addView(button("导出 JSON") { requestExport() })
        fileTools.addView(button("导入 JSON") { requestImport(false) })
        body.addView(fileTools)
        body.addView(button("修复损坏的任务文件（需有效 JSON 备份）") { requestImport(true) })
        task({
            TodoStore.get(host).lists() to
                TodoStore.get(host).listItems(selectedFilter, searchText, selectedList, 120)
        }) { outcome ->
            outcome.onFailure(::error).onSuccess { (lists, page) ->
                val listPicker = Spinner(host)
                val listNames = listOf("全部清单") + lists.map { it["title"].toString() }
                val listIds = listOf<String?>(null) + lists.map { it["id"] as String }
                listPicker.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, listNames)
                listPicker.setSelection(listIds.indexOf(selectedList).coerceAtLeast(0))
                body.addView(label("清单"))
                body.addView(listPicker)
                body.addView(button("切换清单") {
                    selectedList = listIds[listPicker.selectedItemPosition]
                    render()
                })
                body.addView(button("新增清单") { promptCreateList() })
                if (selectedList != null && selectedList != TodoStore.INBOX) {
                    body.addView(button("删除当前清单（事项移入收件箱）") {
                        AlertDialog.Builder(host).setMessage("删除此清单？事项会保留在收件箱。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ ->
                                val id = selectedList ?: return@setPositiveButton
                                execute {
                                    TodoStore.get(host).deleteList(mapOf("id" to id))
                                    selectedList = null
                                    TodoReminders.reconcileAll(host)
                                }
                            }.show()
                    })
                }
                val rows = page["items"] as? List<*> ?: emptyList<Any>()
                body.addView(label("结果：" + rows.size + if (page["hasMore"] == true) "（仅显示前 120 条）" else ""))
                for (raw in rows) {
                    val row = raw as? Map<*, *> ?: continue
                    val id = row["id"] as? String ?: continue
                    val done = row["completedAt"] != null
                    val name = row["title"] as? String ?: ""
                    val due = row["dueDate"] as? String
                    body.addView(button((if (done) "✓ " else "□ ") + name +
                        (if (due == null) "" else " · " + due)) { navigate("detail", id) })
                }
                if (rows.isEmpty()) body.addView(label("暂无匹配事项"))
            }
        }
    }

    private fun promptCreateList() {
        val input = field("", "清单名称")
        AlertDialog.Builder(host).setTitle("新增清单").setView(input)
            .setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
                val name = input.text.toString()
                execute { TodoStore.get(host).createList(
                    mapOf("id" to UUID.randomUUID().toString(), "title" to name)) }
            }.show()
    }

    private fun showDetail() {
        val id = host.intent.getStringExtra(TodoReminders.EXTRA_ITEM)
        val incomingParent = if (id == null) host.intent.getStringExtra(
            "dev.omniflow.todo.parentId") else null
        body.addView(label(if (id == null) "新增事项" else "事项详情", 23f))
        if (incomingParent != null) body.addView(label("子任务，父任务 ID：" + incomingParent))
        task({
            val store = TodoStore.get(host)
            (if (id == null) null else store.getItem(id)) to store.lists()
        }) { outcome ->
            outcome.onFailure(::error).onSuccess { (item, lists) ->
                val title = field(item?.get("title") as? String ?: "", "任务标题")
                val detail = field(item?.get("detail") as? String ?: "", "说明")
                detail.setSingleLine(false)
                detail.minLines = 2
                val dueDate = field(item?.get("dueDate") as? String ?: "", "截止日期 YYYY-MM-DD")
                val dueTime = field(item?.get("dueTime") as? String ?: "", "时间 HH:mm（可空）")
                val tags = field((item?.get("tags") as? List<*>)?.joinToString(",") ?: "", "标签：逗号分隔")
                val priority = Spinner(host)
                priority.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                    listOf("优先级 0", "优先级 1", "优先级 2", "优先级 3"))
                priority.setSelection(((item?.get("priority") as? Number)?.toInt() ?: 1).coerceIn(0, 3))
                val repeat = Spinner(host)
                val codes = listOf("", "daily", "weekly", "monthly")
                repeat.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                    listOf("不重复", "每天", "每周", "每月"))
                repeat.setSelection(codes.indexOf(item?.get("repeatRule") as? String ?: "").coerceAtLeast(0))
                val listPicker = Spinner(host)
                listPicker.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                    lists.map { it["title"].toString() })
                listPicker.setSelection(lists.indexOfFirst { it["id"] == (item?.get("listId") ?: "inbox") }
                    .coerceAtLeast(0))
                val reminder = android.widget.CheckBox(host).apply {
                    text = "开启到期提醒"
                    isChecked = item?.get("remind") == true
                }
                for (view in listOf(title, detail, dueDate, dueTime, tags, priority,
                    repeat, listPicker, reminder)) body.addView(view)
                body.addView(button("保存") {
                    val entry = linkedMapOf<String, Any?>(
                        "title" to title.text.toString(),
                        "detail" to detail.text.toString(),
                        "dueDate" to dueDate.text.toString().ifBlank { null },
                        "dueTime" to dueTime.text.toString().ifBlank { null },
                        "tags" to tags.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        "priority" to priority.selectedItemPosition,
                        "repeatRule" to codes[repeat.selectedItemPosition],
                        "listId" to lists[listPicker.selectedItemPosition]["id"],
                        "parentId" to (item?.get("parentId") ?: incomingParent),
                        "remind" to reminder.isChecked
                    )
                    execute {
                        val store = TodoStore.get(host)
                        val savedId = if (item == null) {
                            val createdId = UUID.randomUUID().toString()
                            store.create(entry + ("id" to createdId))
                            createdId
                        } else {
                            store.edit(entry + mapOf(
                                "id" to item["id"], "expectedRevision" to item["revision"]))
                            item["id"] as String
                        }
                        TodoReminders.reconcile(host, savedId)
                        ui.post { if (!closed) navigate("detail", savedId) }
                    }
                })
                if (item != null) {
                    if (item["completedAt"] == null) body.addView(button("新增子任务") {
                        navigate("detail", parentId = id)
                    })
                    body.addView(button(if (item["completedAt"] == null) "标记完成" else "恢复未完成") {
                        val completed = item["completedAt"] == null
                        execute {
                            val store = TodoStore.get(host)
                            val out = store.complete(mapOf("id" to id, "completed" to completed,
                                "expectedRevision" to item["revision"]))
                            TodoReminders.dismiss(host, id!!)
                            TodoReminders.reconcile(host, id)
                            (out["nextId"] as? String)?.let { TodoReminders.reconcile(host, it) }
                        }
                    })
                    body.addView(button("延后一天") {
                        execute {
                            TodoStore.get(host).postpone(mapOf("id" to id,
                                "expectedRevision" to item["revision"]))
                            TodoReminders.reconcile(host, id!!)
                        }
                    })
                    body.addView(button("稍后提醒 10 分钟") {
                        execute {
                            TodoStore.get(host).snooze(mapOf("id" to id, "minutes" to 10))
                            TodoReminders.reconcile(host, id!!)
                        }
                    })
                    body.addView(button("删除事项") {
                        AlertDialog.Builder(host).setMessage("删除此事项？将保留用于防止复活的墓碑记录。")
                            .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                                execute {
                                    TodoStore.get(host).delete(mapOf("id" to id,
                                        "expectedRevision" to item["revision"]))
                                    TodoReminders.cancel(host, id!!)
                                    TodoReminders.dismiss(host, id)
                                    TodoReminders.reconcileAll(host)
                                    ui.post { if (!closed) navigate("list") }
                                }
                            }.show()
                    })
                }
            }
        }
    }

    private fun showReminders() {
        body.addView(label("提醒设置", 23f))
        task({ TodoReminders.status(host) }) { result ->
            result.onFailure(::error).onSuccess { status ->
                body.addView(label(
                    "启用：" + status["optedIn"] + "\n通知权限：" + status["notificationsGranted"] +
                    "\n精确闹钟：" + status["exactAllowed"] + "\n时区：" + status["zone"]
                ))
                body.addView(button(if (status["optedIn"] == true) "关闭提醒" else "启用提醒") {
                    execute { TodoReminders.setOptedIn(host, status["optedIn"] != true) }
                })
                if (Build.VERSION.SDK_INT >= 33 &&
                    host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                    body.addView(button("申请通知权限") {
                        host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                            TodoReminders.NOTIFICATION_REQUEST)
                    })
                }
                if (Build.VERSION.SDK_INT >= 31 && status["exactAllowed"] != true)
                    body.addView(button("系统精确闹钟设置") {
                        runCatching { TodoReminders.openExactAlarmSettings(host) }.onFailure(::error)
                    })
                body.addView(button("重新核对提醒") { execute { TodoReminders.reconcileAll(host) } })
            }
        }
    }

    private fun requestExport() {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "OmniFlow-Tasks.json")
        }, 4101)
    }
    private fun requestImport(recovery: Boolean) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }, if (recovery) 4103 else 4102)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            4101 -> execute {
                val raw = TodoStore.get(host).exportJson().toByteArray(Charsets.UTF_8)
                host.contentResolver.openOutputStream(uri, "wt")?.use { it.write(raw) }
                    ?: throw TodoRejected("EXPORT_STREAM_UNAVAILABLE")
            }
            4102, 4103 -> {
                val disasterRecovery = requestCode == 4103
                requestedImport = uri
                AlertDialog.Builder(host)
                    .setTitle(if (disasterRecovery) "损坏文件恢复确认" else "恢复待办 JSON")
                    .setMessage(if (disasterRecovery)
                        "仅当主文件损坏时才执行。会保留完整原始文件证据，并用有效备份重建任务数据与提醒。"
                        else "将替换当前任务文件。确认已有备份，导入内容必须经过完整校验。")
                    .setNegativeButton("取消") { _, _ -> requestedImport = null }
                    .setPositiveButton("确认恢复") { _, _ ->
                        val source = requestedImport ?: return@setPositiveButton
                        requestedImport = null
                        execute {
                            val input = host.contentResolver.openInputStream(source)
                                ?: throw TodoRejected("IMPORT_STREAM_UNAVAILABLE")
                            val raw = input.use {
                                val bytes = it.readBytes()
                                if (bytes.size > 6 * 1024 * 1024) throw TodoRejected("IMPORT_TOO_LARGE")
                                val text = Charsets.UTF_8.newDecoder().decode(
                                    java.nio.ByteBuffer.wrap(bytes)).toString()
                                text
                            }
                            val store = TodoStore.get(host)
                            if (disasterRecovery) store.recoverCorruptJson(raw, confirmed = true)
                            else store.restoreJson(raw, store.snapshot().source.revision, confirmed = true)
                            TodoReminders.reconcileAll(host)
                        }
                    }.show()
            }
        }
    }

    override fun onResume() {
        if (::body.isInitialized && route == "reminders") render()
    }
    override fun onDestroy() {
        closed = true
        requestedImport = null
        worker.shutdownNow()
    }
}
