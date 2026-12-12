package dev.omniflow.actions

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Native, resource-free screen; no Flutter/Dart runtime from an optional ZIP. */
class ActionsZipScreen(host: ModuleHostActivity, private val route: String) :
    HostedModuleScreen(host) {
    private val store = ActionsZipStore(host)
    private val executor = ActionsZipExecutor(host)
    private val flowSessionId: String? = host.intent
        .getStringExtra("actions.flowSessionId")
        ?.takeIf(ActionsZipPolicy::validId)
        .takeIf { route == "review" }
    private var errorText: String? = null
    private var previewDialogOpen = false
    private val localFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).apply {
        isLenient = false
    }

    override fun onCreate(state: Bundle?) {
        if (route !in setOf("review", "runs", "flows")) {
            host.finish(); return
        }
        render()
    }

    override fun onResume() { render() }

    private fun text(parent: LinearLayout, value: String, size: Float = 15f) {
        parent.addView(TextView(host).apply {
            text = value
            textSize = size
            setPadding(0, 6, 0, 8)
        })
    }

    private fun button(parent: LinearLayout, title: String, action: () -> Unit) {
        parent.addView(Button(host).apply {
            text = title
            setOnClickListener { safe(action) }
        })
    }

    private fun line(): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20, 16, 20, 24)
    }

    private fun screen(title: String, block: (LinearLayout) -> Unit) {
        val root = line()
        text(root, title, 22f)
        text(root, "不依赖 AI · 固定动作白名单 · 逐次人工确认", 13f)
        val bar = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, destination) in listOf(
            "审阅" to "review", "运行" to "runs", "流程" to "flows"
        )) {
            val b = Button(host).apply {
                text = label
                setEnabled(destination != route)
                setOnClickListener { go(destination) }
            }
            bar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bar)
        errorText?.let { text(root, "提示：$it") }
        block(root)
        val scroll = ScrollView(host).apply { isFillViewport = true; addView(root) }
        host.setContentView(scroll)
    }

    private fun safe(block: () -> Unit) {
        try { block() }
        catch (error: ActionRejected) {
            errorText = error.code + "： " + (error.message ?: "操作被拒绝")
            render()
        } catch (_: Exception) {
            errorText = "OPERATION_FAILED：无法验证或保存本次操作"
            render()
        }
    }

    private fun go(destination: String, sessionId: String? = null) {
        val intent = ModuleHostActivity.intentFor(host, "actions", destination)
        if (sessionId != null) intent.putExtra("actions.flowSessionId", sessionId)
        host.startActivity(intent)
    }

    private fun render() {
        try {
            val state = store.snapshot()
            when (route) {
                "review" -> reviewPage(state)
                "runs" -> runsPage(state)
                "flows" -> flowsPage(state)
            }
        } catch (error: ActionRejected) {
            screen("Actions · 已阻断执行") { root ->
                text(root, error.code + "： " + error.message)
                text(root, "不会覆盖或修复不可信数据。请保留原始存储进行人工诊断。")
            }
        }
    }

    private fun reviewPage(state: ActionState) = screen("Actions · 动作审阅") { root ->
        if (flowSessionId != null) {
            text(root, "顺序流程：仅可审阅当前步骤；运行失败或未知时停止。")
            val expected = try { store.expectedStep(state, flowSessionId) }
                catch (error: ActionRejected) {
                    text(root, error.code + "：" + error.message)
                    null
                }
            if (expected != null) {
                text(root, expected.label + "（" + expected.kind.title + "）")
                button(root, "预览并确认本步骤") { preview(expected) }
            }
            return@screen
        }
        button(root, "新建动作草稿") { chooseKind() }
        if (state.drafts.isEmpty()) text(root, "尚无草稿。可以从固定动作类型创建，无需 AI。")
        for (draft in state.drafts.asReversed()) {
            text(root, draft.label + " · " + draft.kind.category + " / " +
                draft.kind.title + " · v" + draft.revision)
            button(root, "编辑参数") { editDraft(draft.kind, draft) }
            button(root, "预览并确认") { preview(draft) }
            button(root, "删除草稿") {
                AlertDialog.Builder(host).setTitle("删除动作草稿？")
                    .setMessage("该操作会移除引用此草稿的未执行流程，不删除运行记录。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        safe { store.deleteDraft(draft.id); errorText = null; render() }
                    }.show()
            }
        }
    }

    private fun chooseKind() {
        val all = ActionKind.values()
        AlertDialog.Builder(host).setTitle("选择固定动作类型")
            .setItems(all.map { it.category + " · " + it.title }.toTypedArray()) { _, index ->
                safe { editDraft(all[index], null) }
            }.show()
    }

    private fun field(parent: LinearLayout, label: String, value: String,
                      multiline: Boolean = false): EditText {
        text(parent, label)
        return EditText(host).apply {
            setText(value)
            isSingleLine = !multiline
            if (multiline) {
                minLines = 3
                maxLines = 8
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else inputType = InputType.TYPE_CLASS_TEXT
            parent.addView(this)
        }
    }

    private fun choice(parent: LinearLayout, labels: List<String>, selected: Int = 0): Spinner =
        Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(selected)
            parent.addView(this)
        }

    private fun editDraft(kind: ActionKind, existing: ActionDraft?) {
        val form = line()
        val title = field(form, "草稿名称", existing?.label ?: kind.title)
        val fields = linkedMapOf<String, EditText>()
        for (key in when (kind) {
            ActionKind.COPY_TEXT -> listOf("text")
            ActionKind.OPEN_APP -> emptyList()
            ActionKind.OPEN_URL_EXTERNAL -> listOf("url")
            ActionKind.ALARM -> listOf("hour", "minute")
            ActionKind.CALENDAR_DRAFT -> listOf("title", "startUtcMs", "durationMinutes", "location")
        }) {
            val label = when (key) {
                "text" -> "复制的文本（仅保存在私有草稿，不写入审计）"
                "url" -> "HTTP(S) 网址"
                "hour" -> "今天的小时（0—23）"
                "minute" -> "分钟（0—59）"
                "title" -> "日历标题"
                "startUtcMs" -> "当地日期和时间（yyyy-MM-dd HH:mm）"
                "durationMinutes" -> "持续分钟数（5—720）"
                "location" -> "地点（可选）"
                else -> key
            }
            val original = existing?.args?.get(key).orEmpty()
            val displayed = if (key == "startUtcMs")
                original.toLongOrNull()?.let { localFormat.format(Date(it)) }.orEmpty()
            else original
            fields[key] = field(form, label, displayed, key == "text")
        }
        val targets = if (kind == ActionKind.COPY_TEXT) emptyList()
            else executor.targets(kind)
        val targetSpinner = if (kind == ActionKind.COPY_TEXT) null else {
            text(form, "目标应用（仅显示系统可验证的已安装处理器）")
            val names = listOf("请选择目标应用") + targets.map {
                it.label + "（" + it.packageName + "）"
            }
            val selected = targets.indexOfFirst {
                it.packageName == existing?.args?.get("package")
            }.let { if (it < 0) 0 else it + 1 }
            choice(form, names, selected)
        }
        text(form, "权限与目标将在预览及提交前再次核对；不允许脚本、未知参数或后台自动执行。", 13f)
        AlertDialog.Builder(host).setTitle(if (existing == null) "新建草稿" else "修改草稿")
            .setView(ScrollView(host).apply { addView(form) })
            .setNegativeButton("取消", null)
            .setPositiveButton("保存草稿") { _, _ ->
                safe {
                    val args = fields.mapValues { it.value.text.toString().trim() }
                        .filterValues { it.isNotEmpty() }.toMutableMap()
                    if (targetSpinner != null) {
                        val pos = targetSpinner.selectedItemPosition - 1
                        if (pos !in targets.indices)
                            throw ActionRejected("NO_TARGET", "请明确选择目标应用")
                        args["package"] = targets[pos].packageName
                    }
                    if (kind == ActionKind.CALENDAR_DRAFT) {
                        val local = fields["startUtcMs"]?.text?.toString()?.trim().orEmpty()
                        val parsed = try { localFormat.parse(local) } catch (_: Exception) { null }
                        if (parsed == null || localFormat.format(parsed) != local ||
                            listOf(-3600000L, 3600000L).any { shift ->
                                localFormat.format(Date(parsed.time + shift)) == local
                            }) throw ActionRejected("INVALID_TIME", "日期不存在、存在夏令时重叠或格式无效")
                        args["startUtcMs"] = parsed.time.toString()
                    }
                    val draft = ActionDraft(existing?.id ?: ActionsZipPolicy.newId(), kind,
                        title.text.toString().trim(), args,
                        revision = (existing?.revision ?: 0) + 1)
                    store.saveDraft(draft)
                    errorText = "草稿已持久保存；未执行任何动作"
                    render()
                }
            }.show()
    }

    private data class Ticket(
        val runId: String, val draftId: String, val fingerprint: String,
        val issuedAtMs: Long, val sessionId: String?
    ) {
        var consumed: Boolean = false
    }

    private fun preview(selected: ActionDraft) {
        if (previewDialogOpen) return
        val state = store.snapshot()
        if (flowSessionId != null &&
            store.expectedStep(state, flowSessionId).id != selected.id)
            throw ActionRejected("STALE_FLOW", "此草稿不是当前流程步骤")
        val current = state.drafts.firstOrNull { it.id == selected.id }
            ?: throw ActionRejected("MISSING_DRAFT", "草稿已删除")
        executor.preflight(current)
        val ticket = Ticket(ActionsZipPolicy.newId(), current.id,
            ActionsZipPolicy.fingerprint(current), System.currentTimeMillis(), flowSessionId)
        previewDialogOpen = true
        AlertDialog.Builder(host).setTitle("人工审阅与逐次批准")
            .setMessage(ActionsZipPolicy.preview(current, executor.targetLabel(current)))
            .setNegativeButton("取消执行") { _, _ ->
                safe {
                    if (!ticket.consumed) store.cancel(current)
                    ticket.consumed = true
                    errorText = "用户取消；未调用外部接口"
                    render()
                }
            }
            .setPositiveButton("批准并执行一次") { _, _ ->
                safe {
                    if (ticket.consumed) throw ActionRejected("ALREADY_CONSUMED", "批准已消耗")
                    ticket.consumed = true
                    if (System.currentTimeMillis() - ticket.issuedAtMs !in 0..120000)
                        throw ActionRejected("APPROVAL_EXPIRED", "批准窗口已失效，请重新预览")
                    val reread = store.snapshot().drafts.firstOrNull { it.id == ticket.draftId }
                        ?: throw ActionRejected("MISSING_DRAFT", "草稿已删除")
                    if (ActionsZipPolicy.fingerprint(reread) != ticket.fingerprint)
                        throw ActionRejected("STALE_PLAN", "草稿已修改，请重新审阅")
                    executor.preflight(reread)
                    // Serialize live execution against reconcile; reserve is durable
                    // before the first platform side effect.
                    val result = store.performOnce(ticket.runId, reread,
                        ticket.fingerprint, ticket.sessionId) {
                        executor.executeAfterReserve(reread)
                    }
                    errorText = result.status.name + "：" + result.detail
                    render()
                }
            }.setOnCancelListener {
                safe {
                    if (!ticket.consumed) store.cancel(current)
                    ticket.consumed = true
                    errorText = "用户退出批准窗口；未执行动作"
                    render()
                }
            }.setOnDismissListener { previewDialogOpen = false }.show()
    }

    private fun runsPage(state: ActionState) = screen("Actions · 执行记录") { root ->
        button(root, "只核对中断回执（不执行动作）") {
            val count = store.reconcile()
            errorText = "已核对 $count 项中断记录，不会自动重试"
            render()
        }
        if (state.runs.isEmpty()) text(root, "尚无执行记录。")
        for (r in state.runs.asReversed().take(150)) {
            text(root, Date(r.timeMs).toString() + " · " + r.kind.title +
                "\n" + r.status.name + " · " + r.receipt +
                "\n" + r.detail + "\n身份：" + r.id)
            if (r.status == RunStatus.LAUNCHED_EXTERNAL) button(root, "我已在目标应用完成") {
                AlertDialog.Builder(host).setTitle("仅人工标记完成")
                    .setMessage("此标记不是系统验证的业务成功回执。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("标记") { _, _ ->
                        safe { store.userMarkCompleted(r.id); render() }
                    }.show()
            }
        }
        if (state.runs.size > 150) text(root, "仅显示最近 150 条；完整回执仍保存在本地。")
    }

    private fun flowsPage(state: ActionState) = screen("Actions · 顺序流程") { root ->
        text(root, "仅支持两至三个已保存的动作，按次序逐步审阅与人工批准。没有循环、脚本执行或后台自动重放。")
        button(root, "新建顺序流程") { createFlow(state) }
        for (flow in state.flows) {
            text(root, flow.label + " · " + flow.stepIds.size + " 步")
            button(root, "开始新的逐步执行") {
                val session = store.startFlow(flow.id)
                go("review", session.id)
            }
            button(root, "删除流程") {
                AlertDialog.Builder(host).setTitle("删除流程？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        safe { store.deleteFlow(flow.id); render() }
                    }.show()
            }
        }
        if (state.sessions.isNotEmpty()) text(root, "流程运行", 18f)
        for (session in state.sessions.asReversed().take(40)) {
            val flow = state.flows.firstOrNull { it.id == session.flowId }
            if (flow == null) continue
            text(root, flow.label + " · " + session.nextIndex + "/" + flow.stepIds.size)
            if (session.nextIndex >= flow.stepIds.size) {
                text(root, "所有步骤均经确认完成；不是自动化脚本。")
            } else if (session.lastRunId == null) {
                button(root, "审阅第 " + (session.nextIndex + 1) + " 步") {
                    go("review", session.id)
                }
            } else {
                val run = state.runs.firstOrNull { it.id == session.lastRunId }
                text(root, "最近回执：" + (run?.status?.name ?: "MISSING_RECEIPT"))
                if (run?.status in setOf(RunStatus.CONFIRMED, RunStatus.USER_MARKED_COMPLETED))
                    button(root, "确认进入下一步") { store.advanceFlow(session.id); render() }
                else if (run?.status == RunStatus.LAUNCHED_EXTERNAL)
                    button(root, "在运行记录中标记实际完成情况") { go("runs") }
                else text(root, "暂停：失败或未知不能自动重放，请人工核查。")
            }
        }
    }

    private fun createFlow(state: ActionState) {
        if (state.drafts.size < 2)
            throw ActionRejected("NEED_DRAFTS", "至少创建两个受控动作草稿")
        val form = line()
        val title = field(form, "流程名称", "我的顺序流程")
        val labels = listOf("不选择") + state.drafts.map { it.label + " · " + it.kind.title }
        val inputs = (0..2).map { index ->
            text(form, "第 " + (index + 1) + " 步" + if (index == 2) "（可选）" else "")
            choice(form, labels)
        }
        AlertDialog.Builder(host).setTitle("建立受控流程")
            .setView(ScrollView(host).apply { addView(form) })
            .setNegativeButton("取消", null)
            .setPositiveButton("保存流程") { _, _ ->
                safe {
                    val ids = inputs.mapNotNull { spinner ->
                        state.drafts.getOrNull(spinner.selectedItemPosition - 1)?.id
                    }
                    store.saveFlow(title.text.toString().trim(), ids)
                    errorText = "流程已保存；不会自动执行"
                    render()
                }
            }.show()
    }
}
