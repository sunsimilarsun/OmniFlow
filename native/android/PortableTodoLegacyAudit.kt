package dev.omniflow.omniflow

/**
 * S04 B1 adapter for a future single-read-transaction TodoStore capture.
 * It never queries a DB. Callers must supply ALL raw table rows and SQL COUNT(*)
 * results from ONE SQLite read transaction; a UI list/get loop is insufficient.
 */
internal data class PortableTodoLegacyCapture(
    val dbVersion: Int,
    val declaredListCount: Int,
    val declaredTaskCount: Int,
    val declaredScheduleCount: Int,
    val listRows: List<Map<String, Any?>>,
    val joinedTaskRows: List<Map<String, Any?>>,
    val scheduleRows: List<Map<String, Any?>>
)

internal data class PortableTodoLegacyInspection(
    val snapshotCandidate: PortableTodoSnapshot?,
    val observedListCount: Int,
    val observedTaskCount: Int,
    val observedScheduleCount: Int,
    val previewHash: String?,
    val warnings: List<String>,
    val blockers: List<String>,
    /** A pure adapter cannot attest to transaction isolation or legacy authority. */
    val consistentReadProven: Boolean = false
) {
    val safeToActivate: Boolean get() = false
}

/**
 * No artificial UUIDs for old tasks; no inferred deleted records or recurring
 * predecessors. The preview hash is a reproducible normalized *candidate*
 * fingerprint and MUST NOT be promoted to a verified source SHA/receipt.
 */
internal object PortableTodoLegacyAudit {
    private fun invalid(code: String): Nothing = throw PortableTodoRejected(code)

    private fun listRow(row: Map<String, Any?>): PortableTodoList {
        fun str(name: String): String = row[name] as? String ?: invalid("INVALID_LIST_" + name)
        fun long(name: String): Long = row[name] as? Long ?: invalid("INVALID_LIST_" + name)
        return PortableTodoList(str("id"), str("title"), long("sort_order"), long("created_at"))
    }

    fun inspect(input: PortableTodoLegacyCapture): PortableTodoLegacyInspection {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val counts = listOf(input.declaredListCount, input.declaredTaskCount,
            input.declaredScheduleCount)
        if (input.dbVersion != 1) blockers += "UNSUPPORTED_LEGACY_DB_VERSION"
        if (counts.any { it < 0 }) blockers += "INVALID_LEGACY_COUNTS"
        if (input.listRows.size != input.declaredListCount ||
            input.joinedTaskRows.size != input.declaredTaskCount ||
            input.scheduleRows.size != input.declaredScheduleCount) {
            blockers += "PARTIAL_SQLITE_CAPTURE"
        }
        if (input.listRows.size > 1000 || input.joinedTaskRows.size > 50_000 ||
            input.scheduleRows.size > 50_000) blockers += "LEGACY_RECORD_LIMIT"

        val lists = runCatching { input.listRows.map(::listRow) }.getOrElse {
            blockers.add((it as? PortableTodoRejected)?.code ?: "INVALID_LEGACY_LIST_ROW")
            emptyList()
        }
        val tasks = runCatching {
            input.joinedTaskRows.map(PortableTodoLegacyRow::fromWire)
        }.getOrElse {
            blockers.add((it as? PortableTodoRejected)?.code ?: "INVALID_LEGACY_TASK_ROW")
            emptyList()
        }
        val ids = tasks.map { it.id }.toSet()
        val taskById = tasks.associateBy { it.id }
        val schedulesSeen = mutableSetOf<String>()
        for (row in input.scheduleRows) {
            val id = row["item_id"] as? String
            val rev = row["item_revision"] as? Long
            val state = row["state"] as? String
            val updated = row["updated_at"] as? Long
            if (id == null || rev == null || rev < 1 || state == null ||
                updated == null || updated < 0 ||
                (row["trigger_at"] != null && row["trigger_at"] !is Long) ||
                (row["snooze_until"] != null && row["snooze_until"] !is Long)) {
                blockers += "INVALID_LEGACY_SCHEDULE_ROW"
                continue
            }
            if (!schedulesSeen.add(id)) blockers += "DUPLICATE_LEGACY_SCHEDULE_ID"
            if (id !in ids) warnings += "ORPHAN_LEGACY_SCHEDULE:" + id
            if (taskById[id]?.revision != rev) warnings += "STALE_LEGACY_SCHEDULE:" + id
        }
        for (task in tasks) {
            task.parentId?.let { parentId ->
                val parent = taskById[parentId]
                if (parent != null && parent.listId != task.listId)
                    warnings += "LEGACY_CROSS_LIST_PARENT:" + task.id
            }
            if (task.repeatRule.isNotEmpty() && task.completedAt != null) {
                warnings += "UNRECOVERABLE_LEGACY_OCCURRENCE_LINK:" + task.id
            }
        }

        val candidate = if (blockers.isEmpty()) {
            PortableTodoSnapshot(
                snapshotId = "00000000-0000-0000-0000-000000000001",
                capturedAt = 0,
                source = PortableTodoSource("legacy_sqlite_v1",
                    "UNVERIFIED_PREVIEW", "0".repeat(64), false),
                lists = lists, tasks = tasks
            ).let { raw ->
                try {
                    PortableTodoRules.validate(raw)
                    raw
                } catch (e: PortableTodoRejected) {
                    blockers += e.code
                    null
                }
            }
        } else null
        val preview = candidate?.let {
            val normalized = it.copy(
                lists = it.lists.sortedBy { row -> row.id },
                tasks = it.tasks.sortedBy { row -> row.id }
            )
            PortableTodoRules.sha256Utf8(PortableTodoJson.encode(normalized))
        }
        return PortableTodoLegacyInspection(
            candidate, input.listRows.size, input.joinedTaskRows.size,
            input.scheduleRows.size, preview, warnings.distinct(), blockers.distinct()
        )
    }
}
