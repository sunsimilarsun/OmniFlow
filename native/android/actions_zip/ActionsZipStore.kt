package dev.omniflow.actions

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class RunStatus {
    EXECUTING, CONFIRMED, LAUNCHED_EXTERNAL, USER_MARKED_COMPLETED,
    FAILED, UNKNOWN, CANCELLED
}
data class ActionRun(
    val id: String, val draftId: String, val kind: ActionKind,
    val status: RunStatus, val receipt: String, val detail: String,
    val timeMs: Long, val sessionId: String? = null
)
data class ActionFlow(val id: String, val label: String, val stepIds: List<String>)
data class FlowSession(
    val id: String, val flowId: String, val nextIndex: Int,
    val lastRunId: String?
)
data class ActionState(
    val drafts: List<ActionDraft> = emptyList(),
    val runs: List<ActionRun> = emptyList(),
    val flows: List<ActionFlow> = emptyList(),
    val sessions: List<FlowSession> = emptyList()
)

/**
 * A single committed snapshot and an unpruned one-shot ledger share an atomic
 * SharedPreferences transaction. A destroyed process never restores approval.
 * History is metadata-only: no command text, URLs or parameters in run receipts.
 */
class ActionsZipStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "omniflow.actions.zip.v1", Context.MODE_PRIVATE
    )
    companion object {
        private val LOCK = Any()
        private const val KEY = "state"
        private const val MAX_DRAFTS = 100
        private const val MAX_RUNS = 5000
        private const val MAX_FLOWS = 40
        private const val MAX_SESSIONS = 200
    }

    fun snapshot(): ActionState = synchronized(LOCK) { readLocked() }

    private fun readLocked(): ActionState {
        val stored = prefs.getString(KEY, null) ?: return ActionState()
        try {
            val raw = JSONObject(stored)
            if (raw.getInt("schemaVersion") != 1) throw IllegalArgumentException("schema")
            fun objectList(name: String): List<JSONObject> {
                val arr = raw.getJSONArray(name)
                if (arr.length() > 5000) throw IllegalArgumentException("excessive entries")
                return (0 until arr.length()).map { arr.getJSONObject(it) }
            }
            val drafts = objectList("drafts").map { x ->
                val args = x.getJSONObject("args")
                val fields = args.keys().asSequence().toList()
                if (fields.size > 8) throw IllegalArgumentException("draft fields")
                ActionDraft(
                    x.getString("id"), ActionKind.valueOf(x.getString("kind")),
                    x.getString("label"),
                    fields.associateWith { key -> args.getString(key) },
                    x.getInt("revision")
                ).also {
                    ActionsZipPolicy.requireId(it.id)
                    if (it.label.length !in 1..80 || it.revision !in 1..1000000)
                        throw IllegalArgumentException("invalid draft identity")
                }
            }
            val runs = objectList("runs").map { x ->
                ActionRun(x.getString("id"), x.getString("draftId"),
                    ActionKind.valueOf(x.getString("kind")),
                    RunStatus.valueOf(x.getString("status")),
                    x.getString("receipt"), x.getString("detail"), x.getLong("timeMs"),
                    x.optString("sessionId").takeIf { it.isNotEmpty() }
                ).also { ActionsZipPolicy.requireId(it.id) }
            }
            val flows = objectList("flows").map { x ->
                val ids = x.getJSONArray("stepIds")
                ActionFlow(x.getString("id"), x.getString("label"),
                    (0 until ids.length()).map { ids.getString(it) })
            }
            val sessions = objectList("sessions").map { x ->
                FlowSession(x.getString("id"), x.getString("flowId"),
                    x.getInt("nextIndex"), x.optString("lastRunId")
                        .takeIf { it.isNotEmpty() })
            }
            if (drafts.size > MAX_DRAFTS || runs.size > MAX_RUNS ||
                flows.size > MAX_FLOWS || sessions.size > MAX_SESSIONS ||
                drafts.map { it.id }.toSet().size != drafts.size ||
                runs.map { it.id }.toSet().size != runs.size ||
                flows.map { it.id }.toSet().size != flows.size ||
                sessions.map { it.id }.toSet().size != sessions.size ||
                flows.any { it.stepIds.size !in 2..3 } ||
                sessions.any { !ActionsZipPolicy.validId(it.id) ||
                    it.nextIndex < 0 || it.nextIndex > 3 }
            ) throw IllegalArgumentException("state boundaries")
            return ActionState(drafts, runs, flows, sessions)
        } catch (error: Exception) {
            throw ActionRejected("STORE_CORRUPT",
                "动作数据不可验证，已禁止执行；请保留原文件并进行人工检查")
        }
    }

    private fun encode(state: ActionState): String {
        fun jsonArgs(args: Map<String, String>): JSONObject =
            JSONObject().apply { args.forEach { (k, v) -> put(k, v) } }
        val raw = JSONObject().put("schemaVersion", 1)
        raw.put("drafts", JSONArray().apply {
            state.drafts.forEach { d ->
                put(JSONObject().put("id", d.id).put("kind", d.kind.name)
                    .put("label", d.label).put("revision", d.revision)
                    .put("args", jsonArgs(d.args)))
            }
        })
        raw.put("runs", JSONArray().apply {
            state.runs.forEach { r ->
                put(JSONObject().put("id", r.id).put("draftId", r.draftId)
                    .put("kind", r.kind.name).put("status", r.status.name)
                    .put("receipt", r.receipt).put("detail", r.detail)
                    .put("timeMs", r.timeMs).put("sessionId", r.sessionId ?: ""))
            }
        })
        raw.put("flows", JSONArray().apply {
            state.flows.forEach { f ->
                put(JSONObject().put("id", f.id).put("label", f.label)
                    .put("stepIds", JSONArray(f.stepIds)))
            }
        })
        raw.put("sessions", JSONArray().apply {
            state.sessions.forEach { s ->
                put(JSONObject().put("id", s.id).put("flowId", s.flowId)
                    .put("nextIndex", s.nextIndex)
                    .put("lastRunId", s.lastRunId ?: ""))
            }
        })
        return raw.toString()
    }

    private fun commitLocked(state: ActionState, claim: String? = null) {
        val editor = prefs.edit().putString(KEY, encode(state))
        if (claim != null) editor.putBoolean("once:$claim", true)
        if (!editor.commit()) throw ActionRejected("PERSIST_FAILED",
            "持久化提交失败；本次没有执行任何动作")
    }

    fun saveDraft(draft: ActionDraft) = synchronized(LOCK) {
        ActionsZipPolicy.validate(draft)
        val current = readLocked()
        val previous = current.drafts.firstOrNull { it.id == draft.id }
        if (previous != null && draft.revision != previous.revision + 1)
            throw ActionRejected("STALE_DRAFT", "草稿版本已经改变")
        if (previous == null && draft.revision != 1)
            throw ActionRejected("INVALID_REVISION", "新草稿必须从版本一开始")
        if (current.drafts.size >= MAX_DRAFTS && previous == null)
            throw ActionRejected("DRAFT_LIMIT", "草稿数量达到上限")
        commitLocked(current.copy(drafts = current.drafts.filterNot { it.id == draft.id } + draft))
        Unit
    }

    fun deleteDraft(id: String) = synchronized(LOCK) {
        val current = readLocked()
        if (current.sessions.any { session ->
                val f = current.flows.firstOrNull { it.id == session.flowId }
                f != null && session.nextIndex < f.stepIds.size &&
                    f.stepIds.drop(session.nextIndex).contains(id)
            }) throw ActionRejected("FLOW_IN_PROGRESS", "草稿仍用于进行中的流程")
        commitLocked(current.copy(drafts = current.drafts.filterNot { it.id == id },
            flows = current.flows.filterNot { it.stepIds.contains(id) }))
        Unit
    }

    fun saveFlow(label: String, ids: List<String>): ActionFlow = synchronized(LOCK) {
        val current = readLocked()
        if (label.isBlank() || label.length > 80 || ids.size !in 2..3 ||
            ids.distinct().size != ids.size || ids.any { id ->
                current.drafts.none { it.id == id }
            }) throw ActionRejected("INVALID_FLOW", "仅允许两到三个已保存的不同动作组成顺序流程")
        if (current.flows.size >= MAX_FLOWS)
            throw ActionRejected("FLOW_LIMIT", "流程数量达到上限")
        val flow = ActionFlow(ActionsZipPolicy.newId(), label, ids)
        commitLocked(current.copy(flows = current.flows + flow))
        flow
    }

    fun deleteFlow(id: String) = synchronized(LOCK) {
        val current = readLocked()
        if (current.sessions.any { it.flowId == id &&
                it.nextIndex < (current.flows.firstOrNull { f -> f.id == id }?.stepIds?.size ?: 0) })
            throw ActionRejected("FLOW_IN_PROGRESS", "必须先完成正在执行的流程")
        commitLocked(current.copy(flows = current.flows.filterNot { it.id == id }))
        Unit
    }

    fun startFlow(id: String): FlowSession = synchronized(LOCK) {
        val current = readLocked()
        if (current.flows.none { it.id == id })
            throw ActionRejected("MISSING_FLOW", "流程已删除")
        if (current.sessions.size >= MAX_SESSIONS)
            throw ActionRejected("SESSION_LIMIT", "流程历史达到上限")
        val session = FlowSession(ActionsZipPolicy.newId(), id, 0, null)
        commitLocked(current.copy(sessions = current.sessions + session))
        session
    }

    fun expectedStep(state: ActionState, sessionId: String): ActionDraft {
        val session = state.sessions.firstOrNull { it.id == sessionId }
            ?: throw ActionRejected("MISSING_FLOW", "流程运行不存在")
        val flow = state.flows.firstOrNull { it.id == session.flowId }
            ?: throw ActionRejected("MISSING_FLOW", "流程已删除")
        val draftId = flow.stepIds.getOrNull(session.nextIndex)
            ?: throw ActionRejected("FLOW_COMPLETE", "此流程已全部完成")
        if (session.lastRunId != null)
            throw ActionRejected("FLOW_AWAITING_RECEIPT", "上一步尚未确认完成")
        return state.drafts.firstOrNull { it.id == draftId }
            ?: throw ActionRejected("MISSING_DRAFT", "流程动作已删除")
    }

    /**
     * One-shot claim and EXECUTING record are committed together before any
     * system API call. No pruning of once:* tombstones is permitted.
     */
    fun reserve(runId: String, draft: ActionDraft, fingerprint: String,
                sessionId: String? = null): ActionRun = synchronized(LOCK) {
        ActionsZipPolicy.requireId(runId)
        if (prefs.contains("once:$runId"))
            throw ActionRejected("ALREADY_CONSUMED", "此执行身份已使用；禁止重复副作用")
        val current = readLocked()
        val stored = current.drafts.firstOrNull { it.id == draft.id }
            ?: throw ActionRejected("MISSING_DRAFT", "草稿不存在")
        if (ActionsZipPolicy.fingerprint(stored) != fingerprint ||
            ActionsZipPolicy.fingerprint(draft) != fingerprint)
            throw ActionRejected("STALE_PLAN", "预览之后参数已发生变化")
        ActionsZipPolicy.validate(stored)
        if (current.runs.size >= MAX_RUNS)
            throw ActionRejected("HISTORY_LIMIT", "执行记录已达到安全容量；禁止自动删除原始回执")
        if (sessionId != null &&
            expectedStep(current, sessionId).id != stored.id)
            throw ActionRejected("STALE_FLOW", "流程步骤已改变")
        val record = ActionRun(runId, draft.id, draft.kind, RunStatus.EXECUTING,
            "RESERVED_NO_REPLY", "已持久预留；尚未取得执行回执",
            System.currentTimeMillis(), sessionId)
        commitLocked(current.copy(runs = current.runs + record,
            sessions = current.sessions.map { s ->
                if (s.id == sessionId) s.copy(lastRunId = runId) else s
            }), runId)
        record
    }

    /**
     * Serialize the critical reservation/Android handoff/receipt section against
     * the reconcile worker. A concurrent reconcile must never mark a live
     * handoff UNKNOWN while its platform call is still in progress.
     * No approval survives this synchronous call or process recreation.
     */
    fun performOnce(
        runId: String, draft: ActionDraft, fingerprint: String,
        sessionId: String? = null, operation: () -> ActionExecution
    ): ActionExecution = synchronized(LOCK) {
        reserve(runId, draft, fingerprint, sessionId)
        val outcome = try {
            operation()
        } catch (_: Exception) {
            ActionExecution(RunStatus.UNKNOWN, "LAUNCH_UNCERTAIN",
                "已预留动作但无法确定执行结果，禁止自动重放")
        }
        finish(runId, outcome.status, outcome.receipt, outcome.detail)
        outcome
    }

    /** Status is an observation, never a UI assumption that an external save succeeded. */
    fun finish(runId: String, status: RunStatus, receipt: String, detail: String) =
        synchronized(LOCK) {
            if (status !in setOf(RunStatus.CONFIRMED, RunStatus.LAUNCHED_EXTERNAL,
                    RunStatus.FAILED, RunStatus.UNKNOWN))
                throw ActionRejected("INVALID_RECEIPT", "执行回执类型不合法")
            if (receipt.length !in 1..100 || detail.length > 500)
                throw ActionRejected("INVALID_RECEIPT", "回执过大")
            val current = readLocked()
            val record = current.runs.firstOrNull { it.id == runId }
                ?: throw ActionRejected("MISSING_RUN", "运行记录不存在")
            if (record.status != RunStatus.EXECUTING)
                throw ActionRejected("ALREADY_SETTLED", "执行回执已登记，不能覆盖")
            commitLocked(current.copy(runs = current.runs.map {
                if (it.id == runId) it.copy(status = status, receipt = receipt, detail = detail)
                else it
            }))
            Unit
        }

    fun cancel(draft: ActionDraft) = synchronized(LOCK) {
        val current = readLocked()
        if (current.runs.size >= MAX_RUNS) throw ActionRejected("HISTORY_LIMIT", "运行记录已满")
        val record = ActionRun(ActionsZipPolicy.newId(), draft.id, draft.kind,
            RunStatus.CANCELLED, "USER_CANCELLED", "用户在执行前取消了确认",
            System.currentTimeMillis())
        commitLocked(current.copy(runs = current.runs + record))
        Unit
    }

    fun userMarkCompleted(runId: String) = synchronized(LOCK) {
        val current = readLocked()
        val record = current.runs.firstOrNull { it.id == runId }
            ?: throw ActionRejected("MISSING_RUN", "原运行不存在")
        if (record.status != RunStatus.LAUNCHED_EXTERNAL)
            throw ActionRejected("INVALID_STATE", "仅已交接给外部应用的操作可人工标记完成")
        commitLocked(current.copy(runs = current.runs.map {
            if (it.id == runId) it.copy(status = RunStatus.USER_MARKED_COMPLETED) else it
        }))
        Unit
    }

    fun advanceFlow(id: String) = synchronized(LOCK) {
        val current = readLocked()
        val session = current.sessions.firstOrNull { it.id == id }
            ?: throw ActionRejected("MISSING_FLOW", "流程运行不存在")
        val run = current.runs.firstOrNull { it.id == session.lastRunId }
        if (run?.sessionId != id || run.status !in setOf(
                RunStatus.CONFIRMED, RunStatus.USER_MARKED_COMPLETED
            )) throw ActionRejected("FLOW_AWAITING_RECEIPT", "仅真实完成或用户明确标记后可进入下一步")
        commitLocked(current.copy(sessions = current.sessions.map {
            if (it.id == id) it.copy(nextIndex = it.nextIndex + 1, lastRunId = null)
            else it
        }))
        Unit
    }

    /** Short reconcile only: never call launchers, writers or old approvals. */
    fun reconcile(): Int = synchronized(LOCK) {
        val current = readLocked()
        val count = current.runs.count { it.status == RunStatus.EXECUTING }
        if (count != 0) commitLocked(current.copy(runs = current.runs.map {
            if (it.status == RunStatus.EXECUTING) it.copy(
                status = RunStatus.UNKNOWN,
                detail = "运行中断；未取得确定回执，不会自动重放")
            else it
        }))
        count
    }
}
