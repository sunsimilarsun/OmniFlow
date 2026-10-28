package dev.omniflow.omniflow

/**
 * S04 B1: caller must supply all three legacy SQLite tables and their counts
 * from ONE actual read transaction. This pure adapter CANNOT prove isolation.
 * The source DB and Alarm scheduler are neither read nor modified here.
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
    /** Open business payload ONLY, not the private Alarm rows. */
    val previewHash: String?,
    val warnings: List<String>,
    val blockers: List<String>,
    val consistentReadProven: Boolean = false,
    /** Hash of full typed schedule rows; private audit ONLY, never tasks.json. */
    val privateScheduleHash: String? = null,
    /** Includes both business and schedule digests, still NOT a DB attestation. */
    val captureFingerprint: String? = null
) {
    val safeToActivate: Boolean get() = false
}

internal object PortableTodoLegacyAudit {
    private fun invalid(code: String): Nothing = throw PortableTodoRejected(code)
    private val scheduleStates = setOf(
        "scheduled_exact", "scheduled_inexact", "pending", "fired", "off",
        "completed", "disabled", "expired", "permission_required", "no_time", "error"
    )
    private data class AlarmRow(
        val id: String,
        val revision: Long,
        val trigger: Long?,
        val snooze: Long?,
        val state: String,
        val updated: Long
    )

    private fun listRow(row: Map<String, Any?>): PortableTodoList {
        fun str(name: String): String =
            row[name] as? String ?: invalid("INVALID_LIST_" + name)
        fun long(name: String): Long =
            row[name] as? Long ?: invalid("INVALID_LIST_" + name)
        return PortableTodoList(str("id"), str("title"), long("sort_order"), long("created_at"))
    }

    private fun alarmRow(row: Map<String, Any?>): AlarmRow {
        fun number(key: String): Long? {
            if (!row.containsKey(key)) invalid("INVALID_LEGACY_SCHEDULE_ROW")
            val value = row[key]
            if (value == null) return null
            return value as? Long ?: invalid("INVALID_LEGACY_SCHEDULE_ROW")
        }
        val id = row["item_id"] as? String ?: invalid("INVALID_LEGACY_SCHEDULE_ROW")
        val state = row["state"] as? String ?: invalid("INVALID_LEGACY_SCHEDULE_ROW")
        val rev = number("item_revision") ?: invalid("INVALID_LEGACY_SCHEDULE_ROW")
        val updated = number("updated_at") ?: invalid("INVALID_LEGACY_SCHEDULE_ROW")
        val trigger = number("trigger_at")
        val snooze = number("snooze_until")
        if (rev < 1 || updated < 0 || trigger != null && trigger < 0 ||
            snooze != null && snooze < 0 ||
            state !in scheduleStates) invalid("INVALID_LEGACY_SCHEDULE_ROW")
        return AlarmRow(id, rev, trigger, snooze, state, updated)
    }

    /** Length-prefixed source fields avoid delimiter ambiguity and row-order drift. */
    private fun privateDigest(rows: List<AlarmRow>): String {
        val text = StringBuilder("omniflow.todo.private-schedule.v1\n")
        for (row in rows.sortedBy { it.id }) {
            for (part in listOf(row.id, row.revision.toString(),
                row.trigger?.toString() ?: "null", row.snooze?.toString() ?: "null",
                row.state, row.updated.toString())) {
                text.append(part.length).append(':').append(part)
            }
            text.append('\n')
        }
        return PortableTodoRules.sha256Utf8(text.toString())
    }

    /**
     * Do not reinterpret a changed schedule-only capture as an identical source.
     * Neither this digest nor previewHash is an S00/SQLite source-attestation.
     */
    fun inspect(input: PortableTodoLegacyCapture): PortableTodoLegacyInspection {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val counts = listOf(input.declaredListCount, input.declaredTaskCount,
            input.declaredScheduleCount)
        if (input.dbVersion !in setOf(1, 2)) blockers += "UNSUPPORTED_LEGACY_DB_VERSION"
        if (counts.any { it < 0 }) blockers += "INVALID_LEGACY_COUNTS"
        if (input.listRows.size != input.declaredListCount ||
            input.joinedTaskRows.size != input.declaredTaskCount ||
            input.scheduleRows.size != input.declaredScheduleCount)
            blockers += "PARTIAL_SQLITE_CAPTURE"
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
        val alarms = runCatching {
            input.scheduleRows.map(::alarmRow)
        }.getOrElse {
            blockers.add((it as? PortableTodoRejected)?.code ?: "INVALID_LEGACY_SCHEDULE_ROW")
            emptyList()
        }
        val taskById = tasks.associateBy { it.id }
        val alarmById = alarms.associateBy { it.id }
        if (alarmById.size != alarms.size) blockers += "DUPLICATE_LEGACY_SCHEDULE_ID"
        for (alarm in alarms) {
            val task = taskById[alarm.id]
            if (task == null) blockers += "ORPHAN_LEGACY_SCHEDULE"
            else if (task.revision != alarm.revision)
                warnings += "STALE_LEGACY_SCHEDULE:" + alarm.id
        }
        // TodoStore.mapRow joins todo_schedule, coalescing missing state to "off".
        // Detect even schedule-only source changes that the JSON export omits.
        if (input.joinedTaskRows.size == tasks.size) {
            for (row in input.joinedTaskRows) {
                val id = row["id"] as? String
                val alarm = if (id == null) null else alarmById[id]
                val state = alarm?.state ?: "off"
                if (row["scheduleState"] != state ||
                    row["scheduledFor"] != alarm?.trigger ||
                    row["snoozeUntil"] != alarm?.snooze)
                    blockers += "JOINED_SCHEDULE_MISMATCH"
            }
        }
        for (task in tasks) {
            task.parentId?.let { parentId ->
                val parent = taskById[parentId]
                if (parent != null && parent.listId != task.listId)
                    warnings += "LEGACY_CROSS_LIST_PARENT:" + task.id
            }
            if (task.repeatRule.isNotEmpty() && task.completedAt != null)
                warnings += "UNRECOVERABLE_LEGACY_OCCURRENCE_LINK:" + task.id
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

        var previewHash: String? = null
        var scheduleHash: String? = null
        var captureHash: String? = null
        if (candidate != null) {
            try {
                val sorted = candidate.copy(
                    lists = candidate.lists.sortedBy { it.id },
                    tasks = candidate.tasks.sortedBy { it.id }
                )
                previewHash = PortableTodoRules.sha256Utf8(PortableTodoJson.encode(sorted))
                scheduleHash = privateDigest(alarms)
                captureHash = PortableTodoRules.sha256Utf8(
                    "omniflow.todo.candidate-audit.v1\n" + previewHash + "\n" +
                        scheduleHash + "\n" + input.dbVersion.toString() + "\n" +
                        input.declaredListCount + ":" + input.declaredTaskCount + ":" +
                        input.declaredScheduleCount
                )
            } catch (e: PortableTodoRejected) {
                blockers += e.code
                previewHash = null
                scheduleHash = null
                captureHash = null
            }
        }
        return PortableTodoLegacyInspection(
            snapshotCandidate = if (blockers.isEmpty()) candidate else null,
            observedListCount = input.listRows.size,
            observedTaskCount = input.joinedTaskRows.size,
            observedScheduleCount = input.scheduleRows.size,
            previewHash = previewHash,
            warnings = warnings.distinct(),
            blockers = blockers.distinct(),
            privateScheduleHash = scheduleHash,
            captureFingerprint = captureHash
        )
    }
}
