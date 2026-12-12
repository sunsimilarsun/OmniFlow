package dev.omniflow.omniflow

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Todo's single authority is Tasks/tasks.json. No SQLite creation or migration. */
internal class TodoRejected(val code: String) : IllegalArgumentException(code)

internal data class TodoTitleCandidate(
    val id: String, val title: String, val completed: Boolean, val dueDate: String?
)

/**
 * File-backed task aggregate. Every mutation validates the COMPLETE PortableTodo
 * snapshot, writes via AtomicFile, and verifies the committed bytes before ACK.
 * Alarm receipts and Home ACKs are revision-keyed *derived* preferences, not
 * another copy of task data. Corrupt files are never replaced with an empty DB.
 */
internal class TodoStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "Tasks")
    private val primaryFile = File(directory, "tasks.json")
    private val file = AtomicFile(primaryFile)
    private val ledger = app.getSharedPreferences("omniflow_todo_schedule_cache_v1", Context.MODE_PRIVATE)
    private val homeAck = app.getSharedPreferences("omniflow_todo_home_ack_v1", Context.MODE_PRIVATE)
    private val initialIdentity = UUID.randomUUID().toString()
    internal val homeProjectionInstanceId = UUID.randomUUID().toString()

    companion object {
        @Volatile private var instance: TodoStore? = null
        fun get(context: Context): TodoStore = instance ?: synchronized(this) {
            instance ?: TodoStore(context).also { instance = it }
        }
        const val INBOX = "inbox"
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val date = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val time = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
        fun validId(raw: Any?): String {
            val value = raw as? String ?: throw TodoRejected("INVALID_ID")
            if (!uuid.matches(value)) throw TodoRejected("INVALID_ID")
            return runCatching { UUID.fromString(value).toString() }
                .getOrElse { throw TodoRejected("INVALID_ID") }
        }
        fun dayAt(now: Long): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now)
        fun localDay(): String = dayAt(System.currentTimeMillis())
        fun shiftDay(value: String, repeat: String, today: String = localDay(), monthlyAnchor: Int? = null): String {
            if (repeat !in setOf("daily", "weekly", "monthly")) throw TodoRejected("INVALID_REPEAT")
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }
            val parsed = runCatching { fmt.parse(value) }.getOrNull()
                ?: throw TodoRejected("INVALID_DATE")
            val cal = Calendar.getInstance().apply { time = parsed }
            val anchor = monthlyAnchor ?: cal.get(Calendar.DAY_OF_MONTH)
            if (anchor !in 1..31) throw TodoRejected("INVALID_REPEAT_ANCHOR")
            for (step in 1..20000) {
                when (repeat) {
                    "daily" -> cal.add(Calendar.DAY_OF_MONTH, 1)
                    "weekly" -> cal.add(Calendar.WEEK_OF_YEAR, 1)
                    else -> {
                        cal.set(Calendar.DAY_OF_MONTH, 1)
                        cal.add(Calendar.MONTH, 1)
                        cal.set(Calendar.DAY_OF_MONTH, minOf(anchor, cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
                    }
                }
                val next = fmt.format(cal.time)
                if (next > today) return next
            }
            throw TodoRejected("REPEAT_RANGE_EXCEEDED")
        }
        fun dueMillis(day: String, hour: String, zone: String): Long {
            val instants = try { PortableTodoRules.wallClockInstants(day, hour, zone) }
                catch (error: PortableTodoRejected) { throw TodoRejected(error.code) }
            // In an autumn overlap consistently choose the earliest instant.
            return instants.firstOrNull() ?: throw TodoRejected("INVALID_LOCAL_TIME")
        }
    }

    private fun empty(): PortableTodoSnapshot = PortableTodoSnapshot(
        snapshotId = initialIdentity, capturedAt = 0L,
        source = PortableTodoSource("file_primary", "0", "0".repeat(64), true),
        lists = emptyList(), tasks = emptyList()
    )
    // AtomicFile.exists is not part of the public Android SDK. A legacy backup
    // alone is still authoritative: AtomicFile.openRead restores it. A .new
    // staging file alone is incomplete and must not be treated as committed.
    fun hasPrimaryFile(): Boolean = primaryFile.exists() ||
        File(primaryFile.path + ".bak").exists()

    private fun validateFileDigest(current: PortableTodoSnapshot) {
        val plain = current.copy(source = current.source.copy(sha256 = "0".repeat(64)))
        if (PortableTodoRules.sha256Utf8(PortableTodoJson.encode(plain)) != current.source.sha256)
            throw TodoRejected("TASK_FILE_HASH_MISMATCH")
    }

    @Synchronized fun snapshot(): PortableTodoSnapshot = try {
        if (!hasPrimaryFile()) empty()
        else PortableTodoJson.decodeUtf8(file.readFully()).also { current ->
            if (current.source.origin != "file_primary" || !current.source.complete ||
                current.source.revision.toLongOrNull() == null ||
                current.source.revision.toLong() <= 0L)
                throw TodoRejected("INVALID_FILE_AUTHORITY")
            validateFileDigest(current)
        }
    } catch (error: TodoRejected) {
        throw error
    } catch (error: PortableTodoRejected) {
        throw TodoRejected("TASK_FILE_" + error.code)
    } catch (_: Exception) {
        throw TodoRejected("TASK_FILE_UNAVAILABLE")
    }

    /** A file readback failure is uncertain, never permission to replay blindly. */
    private fun commit(old: PortableTodoSnapshot, next: PortableTodoSnapshot, redact: Boolean = false) {
        val sequence = old.source.revision.toLongOrNull() ?: throw TodoRejected("INVALID_FILE_REVISION")
        if (sequence == Long.MAX_VALUE) throw TodoRejected("REVISION_EXHAUSTED")
        val revision = (sequence + 1).toString()
        val now = System.currentTimeMillis()
        val provisional = next.copy(
            snapshotId = old.snapshotId, capturedAt = now,
            source = PortableTodoSource("file_primary", revision, "0".repeat(64), true)
        )
        val digest = try {
            PortableTodoRules.sha256Utf8(PortableTodoJson.encode(provisional))
        } catch (error: PortableTodoRejected) {
            throw TodoRejected(error.code)
        }
        val complete = provisional.copy(source = provisional.source.copy(sha256 = digest))
        val bytes = PortableTodoJson.encode(complete).toByteArray(Charsets.UTF_8)
        if (!directory.isDirectory && !directory.mkdirs()) throw TodoRejected("TASK_DIRECTORY_UNAVAILABLE")
        val output = try { file.startWrite() }
            catch (_: Exception) { throw TodoRejected("TASK_WRITE_UNAVAILABLE") }
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (_: Exception) {
            file.failWrite(output)
            throw TodoRejected("TASK_WRITE_UNAVAILABLE")
        }
        val confirmed = try { file.readFully().contentEquals(bytes) }
            catch (_: Exception) { false }
        if (!confirmed) throw TodoRejected("TASK_WRITE_UNCERTAIN")
        runCatching { OptionalFeaturePorts.homeOrNull(app)?.invalidateTodos(app, redact) }
        runCatching { TodoHomeProjectionPublisher.publishTodos(app, this) }
    }

    private fun fail(code: String): Nothing = throw TodoRejected(code)
    private fun checkRevision(task: PortableTodoTask, raw: Map<String, Any?>) {
        if (task.revision != (raw["expectedRevision"] as? Number)?.toLong()) fail("STALE_REVISION")
    }
    private fun title(raw: Any?, limit: Int, name: String): String {
        val text = raw as? String ?: fail("INVALID_" + name)
        if (text.length > limit || text.isBlank() || text.any { it == '\u0000' }) fail("INVALID_" + name)
        return text.trim()
    }
    private fun optionalId(raw: Any?): String? = if (raw == null || raw == "") null else validId(raw)
    private fun active(s: PortableTodoSnapshot): List<PortableTodoTask> =
        s.tasks.filter { it.deletedAt == null }
    private fun find(s: PortableTodoSnapshot, id: String): PortableTodoTask =
        active(s).firstOrNull { it.id == validId(id) } ?: fail("NOT_FOUND")

    private fun draft(raw: Map<String, Any?>, s: PortableTodoSnapshot, id: String,
        old: PortableTodoTask? = null): PortableTodoTask {
        fun field(name: String): Any? = if (raw.containsKey(name)) raw[name] else when (name) {
            "title" -> old?.title; "detail" -> old?.detail; "listId" -> old?.listId
            "tags" -> old?.tags; "priority" -> old?.priority; "dueDate" -> old?.dueDate
            "dueTime" -> old?.dueTime; "zone" -> old?.zone; "repeatRule" -> old?.repeatRule
            "parentId" -> old?.parentId; "linkedContentItemId" -> old?.linkedContentItemId
            "remind" -> old?.remind; else -> null
        }
        val now = System.currentTimeMillis()
        val taskTitle = title(field("title"), 160, "TITLE")
        val detail = (field("detail") ?: "") as? String ?: fail("INVALID_DETAIL")
        if (detail.length > 12000 || '\u0000' in detail) fail("INVALID_DETAIL")
        val tagsRaw = field("tags") ?: emptyList<String>()
        val tags = (tagsRaw as? List<*>)?.map { title(it, 24, "TAG") }
            ?: fail("INVALID_TAGS")
        if (tags.size > 12 || tags.distinct().size != tags.size) fail("INVALID_TAGS")
        val priority = (field("priority") as? Number)?.toInt() ?: 1
        if (priority !in 0..3) fail("INVALID_PRIORITY")
        val listId = (field("listId") as? String)?.ifBlank { INBOX } ?: INBOX
        if (listId != INBOX && s.lists.none { it.id == validId(listId) }) fail("LIST_NOT_FOUND")
        val parent = optionalId(field("parentId"))
        if (parent == id || parent != null && active(s).none { it.id == parent })
            fail("INVALID_PARENT")
        val day = (field("dueDate") as? String)?.takeIf { it.isNotEmpty() }
        val clock = (field("dueTime") as? String)?.takeIf { it.isNotEmpty() }
        if (day != null && !date.matches(day) || clock != null && !time.matches(clock))
            fail("INVALID_DATE_TIME")
        val zone = (field("zone") as? String)?.ifBlank { null } ?: TimeZone.getDefault().id
        val repeat = field("repeatRule") as? String ?: ""
        val remind = field("remind") as? Boolean ?: false
        val linked = optionalId(field("linkedContentItemId"))
        val task = PortableTodoTask(
            id = id, title = taskTitle, detail = detail.trim(), listId = listId,
            tags = tags, priority = priority, completedAt = old?.completedAt,
            dueDate = day, dueTime = clock, zone = zone, repeatRule = repeat,
            parentId = parent, linkedContentItemId = linked, remind = remind,
            snoozeUntil = null, createdAt = old?.createdAt ?: now,
            updatedAt = now, revision = (old?.revision ?: 0L) + 1L,
            generatedFromId = old?.generatedFromId, nextOccurrenceId = old?.nextOccurrenceId,
            seriesId = old?.seriesId, sortOrder = old?.sortOrder
        )
        try { PortableTodoRules.validate(s.copy(tasks = s.tasks.filterNot { it.id == id } + task)) }
        catch (error: PortableTodoRejected) { fail(error.code) }
        return task
    }

    private fun schedule(id: String): JSONObject? = try {
        ledger.getString(id, null)?.let { JSONObject(it) }
    } catch (_: Exception) { null }
    private fun wire(task: PortableTodoTask): Map<String, Any?> {
        val state = schedule(task.id)?.takeIf { it.optLong("revision", -1) == task.revision }
        return mapOf(
            "id" to task.id, "title" to task.title, "detail" to task.detail,
            "listId" to task.listId, "tags" to task.tags, "priority" to task.priority.toLong(),
            "completedAt" to task.completedAt, "dueDate" to task.dueDate,
            "dueTime" to task.dueTime, "zone" to task.zone, "repeatRule" to task.repeatRule,
            "parentId" to task.parentId, "linkedContentItemId" to task.linkedContentItemId,
            "remind" to task.remind, "createdAt" to task.createdAt,
            "updatedAt" to task.updatedAt, "revision" to task.revision,
            "scheduleState" to (state?.optString("state") ?: "off"),
            "scheduledFor" to state?.optLong("trigger")?.takeIf { it > 0L },
            "snoozeUntil" to task.snoozeUntil
        )
    }
    @Synchronized fun getItem(id: String): Map<String, Any?> = wire(find(snapshot(), id))
    @Synchronized fun lists(): List<Map<String, Any?>> = listOf(mapOf("id" to INBOX, "title" to "收件箱")) +
        snapshot().lists.sortedWith(compareBy<PortableTodoList> { it.sortOrder }.thenBy { it.createdAt })
            .map { mapOf("id" to it.id, "title" to it.title) }

    @Synchronized fun listItems(filter: String, search: String, listId: String?, limit: Int): Map<String, Any?> {
        if (limit !in 1..1000 || search.length > 120) fail("INVALID_LIMIT")
        val now = System.currentTimeMillis()
        val today = dayAt(now)
        val clock = SimpleDateFormat("HH:mm", Locale.ROOT).format(now)
        val ids = active(snapshot()).asSequence().filter { task ->
            val d = task.dueDate
            val matches = when (filter) {
                "pending" -> task.completedAt == null
                "today" -> task.completedAt == null && d == today
                "upcoming" -> task.completedAt == null && d != null &&
                    (d > today || d == today && (task.dueTime == null || task.dueTime >= clock))
                "overdue" -> task.completedAt == null && d != null &&
                    (d < today || d == today && task.dueTime != null && task.dueTime < clock)
                "completed" -> task.completedAt != null
                "important" -> task.completedAt == null && task.priority >= 3
                "all" -> true
                else -> fail("INVALID_FILTER")
            }
            matches && (listId == null || task.listId == listId) &&
                (search.isBlank() || listOf(task.title, task.detail).any {
                    it.contains(search.trim(), ignoreCase = true)
                } || task.tags.any { it.contains(search.trim(), ignoreCase = true) })
        }.sortedWith(compareBy<PortableTodoTask> { it.completedAt != null }
            .thenByDescending { it.priority }.thenBy { it.dueDate == null }
            .thenBy { it.dueDate }.thenBy { it.dueTime }.thenByDescending { it.createdAt })
            .take(limit + 1).toList()
        return mapOf("items" to ids.take(limit).map(::wire), "hasMore" to (ids.size > limit))
    }

    @Synchronized fun searchTitleCandidates(query: String, limit: Int): List<TodoTitleCandidate> {
        if (query.isBlank() || query.length > 80 || limit !in 1..40) fail("INVALID_SEARCH")
        return active(snapshot()).asSequence().filter { it.title.contains(query.trim(), true) }
            .sortedWith(compareBy<PortableTodoTask> { it.completedAt != null }.thenByDescending { it.updatedAt })
            .take(limit).map { TodoTitleCandidate(it.id, it.title, it.completedAt != null, it.dueDate) }.toList()
    }
    @Synchronized fun recentTitleCandidates(limit: Int): List<TodoTitleCandidate> {
        if (limit !in 1..160) fail("INVALID_LIMIT")
        return active(snapshot()).sortedWith(compareBy<PortableTodoTask> { it.completedAt != null }
            .thenByDescending { it.updatedAt }).take(limit)
            .map { TodoTitleCandidate(it.id, it.title, it.completedAt != null, it.dueDate) }
    }

    @Synchronized fun create(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val id = validId(raw["id"])
        if (s.tasks.any { it.id == id }) {
            val existing = s.tasks.first { it.id == id }
            if (existing.deletedAt != null) fail("ID_TOMBSTONED")
            return mapOf("item" to wire(existing), "alreadyExists" to true)
        }
        val task = draft(raw, s, id)
        commit(s, s.copy(tasks = s.tasks + task))
        return mapOf("item" to wire(task), "alreadyExists" to false)
    }
    @Synchronized fun edit(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val old = find(s, validId(raw["id"]))
        checkRevision(old, raw)
        val task = draft(raw, s, old.id, old)
        commit(s, s.copy(tasks = s.tasks.map { if (it.id == old.id) task else it }))
        return mapOf("item" to wire(task))
    }
    private fun changeCompletion(s: PortableTodoSnapshot, raw: Map<String, Any?>):
        Pair<PortableTodoSnapshot, String?> {
        val old = find(s, validId(raw["id"]))
        checkRevision(old, raw)
        val completed = raw["completed"] as? Boolean ?: fail("INVALID_COMPLETED")
        if (!completed && old.nextOccurrenceId != null) fail("OCCURRENCE_HAS_NEXT")
        val now = System.currentTimeMillis()
        var nextId: String? = null
        var task = old.copy(completedAt = if (completed) now else null,
            revision = old.revision + 1, updatedAt = now, snoozeUntil = null)
        var next = s.tasks.map { if (it.id == old.id) task else it }
        if (completed && old.completedAt == null && old.repeatRule.isNotEmpty()) {
            val following = UUID.randomUUID().toString()
            val root = old.seriesId ?: old.id
            task = task.copy(seriesId = root, nextOccurrenceId = following)
            next = next.map { if (it.id == old.id) task else it }
            val anchor = if (old.repeatRule == "monthly") {
                val original = s.tasks.firstOrNull { it.id == root }
                original?.dueDate?.substringAfterLast('-')?.toIntOrNull()
            } else null
            next += old.copy(id = following, completedAt = null,
                dueDate = shiftDay(old.dueDate!!, old.repeatRule, monthlyAnchor = anchor),
                createdAt = now, updatedAt = now, revision = 1,
                generatedFromId = old.id, seriesId = root, nextOccurrenceId = null,
                snoozeUntil = null)
            nextId = following
        }
        return s.copy(tasks = next) to nextId
    }
    @Synchronized fun complete(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val (next, nextId) = changeCompletion(s, raw)
        commit(s, next, redact = true)
        return mapOf("item" to wire(find(next, validId(raw["id"]))), "nextId" to nextId)
    }
    private fun changeDelete(s: PortableTodoSnapshot, raw: Map<String, Any?>): PortableTodoSnapshot {
        val old = find(s, validId(raw["id"]))
        checkRevision(old, raw)
        val now = System.currentTimeMillis()
        return s.copy(tasks = s.tasks.map {
            when {
                it.id == old.id -> it.copy(deletedAt = now, updatedAt = now, revision = it.revision + 1)
                it.parentId == old.id -> it.copy(parentId = null, updatedAt = now, revision = it.revision + 1)
                else -> it
            }
        })
    }
    @Synchronized fun delete(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        commit(s, changeDelete(s, raw), redact = true)
        return mapOf("deleted" to true)
    }
    @Synchronized fun batch(raw: Map<String, Any?>): Map<String, Any?> {
        val action = raw["action"] as? String ?: fail("INVALID_ACTION")
        if (action !in setOf("delete", "complete")) fail("INVALID_ACTION")
        val items = raw["items"] as? List<*> ?: fail("INVALID_ITEMS")
        if (items.isEmpty() || items.size > 100) fail("INVALID_ITEMS")
        val ids = hashSetOf<String>()
        val nextIds = mutableListOf<String>()
        var candidate = snapshot()
        val old = candidate
        for (value in items) {
            val input = (value as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
                ?: fail("INVALID_ITEMS")
            if (!ids.add(validId(input["id"]))) fail("DUPLICATE_ID")
            if (action == "delete") candidate = changeDelete(candidate, input)
            else {
                val (updated, created) = changeCompletion(candidate, input + ("completed" to true))
                candidate = updated
                if (created != null) nextIds += created
            }
        }
        commit(old, candidate, redact = true)
        return mapOf("affectedIds" to ids.toList(), "nextIds" to nextIds)
    }
    @Synchronized fun postpone(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val old = find(s, validId(raw["id"]))
        checkRevision(old, raw)
        val base = old.dueDate?.takeIf { it > localDay() } ?: localDay()
        val task = old.copy(dueDate = shiftDay(base, "daily", base), snoozeUntil = null,
            revision = old.revision + 1, updatedAt = System.currentTimeMillis())
        commit(s, s.copy(tasks = s.tasks.map { if (it.id == old.id) task else it }))
        return mapOf("item" to wire(task))
    }
    @Synchronized fun createList(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val id = validId(raw["id"])
        if (id == INBOX || s.lists.any { it.id == id } || s.tasks.any { it.id == id })
            fail("DUPLICATE_ID")
        val name = title(raw["title"], 60, "LIST_TITLE")
        val now = System.currentTimeMillis()
        commit(s, s.copy(lists = s.lists + PortableTodoList(id, name, now, now)))
        return mapOf("id" to id, "title" to name)
    }
    @Synchronized fun deleteList(raw: Map<String, Any?>): Map<String, Any?> {
        val s = snapshot()
        val id = validId(raw["id"])
        if (s.lists.none { it.id == id }) fail("LIST_NOT_FOUND")
        val now = System.currentTimeMillis()
        commit(s, s.copy(
            lists = s.lists.filterNot { it.id == id },
            tasks = s.tasks.map { if (it.listId == id) it.copy(
                listId = INBOX, updatedAt = now, revision = it.revision + 1) else it }
        ))
        return mapOf("deleted" to true)
    }

    /** Alarm metadata is a bounded, disposable revision-scoped cache. */
    @Synchronized fun pendingIds(): List<String> = active(snapshot())
        .filter { it.completedAt == null && it.remind }.map { it.id }
    @Synchronized fun knownScheduleIds(): List<String> = ledger.all.keys.toList()
    @Synchronized fun scheduleSnapshot(id: String): Map<String, Any?>? =
        active(snapshot()).firstOrNull { it.id == validId(id) }?.let(::wire)
    @Synchronized fun scheduleMark(id: String, rev: Long, whenMs: Long?, state: String, snooze: Long? = null): Long {
        val task = active(snapshot()).firstOrNull { it.id == validId(id) } ?: return -1L
        if (task.revision != rev) return -1L
        if (state !in setOf("scheduled_exact", "scheduled_inexact", "off",
                "completed", "disabled", "permission_required", "no_time",
                "expired", "error", "pending", "fired")) fail("INVALID_ALARM_STATE")
        val previous = schedule(id)?.optLong("generation", 0L) ?: 0L
        if (previous == Long.MAX_VALUE) fail("ALARM_GENERATION_EXHAUSTED")
        val generation = previous + 1L
        val text = JSONObject().put("revision", rev).put("trigger", whenMs ?: 0L)
            .put("state", state).put("generation", generation).toString()
        if (!ledger.edit().putString(id, text).commit()) fail("ALARM_LEDGER_UNAVAILABLE")
        return generation
    }
    @Synchronized fun alarmGeneration(id: String): Long =
        schedule(validId(id))?.optLong("generation", -1L) ?: -1L
    @Synchronized fun forgetSchedule(id: String) {
        if (!ledger.edit().remove(validId(id)).commit()) fail("ALARM_LEDGER_UNAVAILABLE")
    }
    @Synchronized fun snooze(raw: Map<String, Any?>): Map<String, Any?> {
        val id = validId(raw["id"])
        val minutes = (raw["minutes"] as? Number)?.toInt() ?: fail("INVALID_SNOOZE")
        if (minutes !in 1..1440) fail("INVALID_SNOOZE")
        val s = snapshot()
        val old = find(s, id)
        if (old.completedAt != null || !old.remind) fail("NOT_REMINDABLE")
        val task = old.copy(snoozeUntil = System.currentTimeMillis() + minutes * 60_000L,
            updatedAt = System.currentTimeMillis(), revision = old.revision + 1)
        commit(s, s.copy(tasks = s.tasks.map { if (it.id == id) task else it }))
        return mapOf("item" to wire(task))
    }
    @Synchronized fun consumeAlarm(id: String, revision: Long, trigger: Long,
        generation: Long): Map<String, Any?>? {
        val item = scheduleSnapshot(id) ?: return null
        if (generation <= 0L || alarmGeneration(id) != generation ||
            item["revision"] != revision || item["completedAt"] != null ||
            item["remind"] != true || item["scheduledFor"] != trigger ||
            item["scheduleState"] !in setOf("scheduled_exact", "scheduled_inexact")) return null
        scheduleMark(id, revision, trigger, "fired")
        return scheduleSnapshot(id)
    }

    @Synchronized fun homeJournal(): HomeProjectionJournalState {
        val s = snapshot()
        val generation = s.source.revision.toLongOrNull() ?: fail("INVALID_FILE_REVISION")
        val stamp = HomeProjectionStamp(s.snapshotId, generation)
        val ack = homeAck.getLong(s.snapshotId, -1L)
        return HomeProjectionJournalState(stamp, minOf(generation, ack))
    }
    @Synchronized fun acknowledgeHome(stamp: HomeProjectionStamp): Boolean {
        if (homeJournal().stamp != stamp) return false
        return homeAck.edit().putLong(stamp.storeId, stamp.generation).commit()
    }
    @Synchronized fun homeFocusSnapshot(now: Long): Pair<TodoHomeSummary, TodoHomeReminder> {
        val today = dayAt(now)
        val clock = SimpleDateFormat("HH:mm", Locale.ROOT).format(now)
        val current = active(snapshot()).filter { it.completedAt == null && it.dueDate != null &&
            it.dueDate <= today }.sortedWith(compareBy<PortableTodoTask> { it.dueDate }
                .thenByDescending { it.priority }.thenBy { it.dueTime })
        val overdue = current.count { it.dueDate!! < today ||
            it.dueDate == today && it.dueTime != null && it.dueTime < clock }
        val titles = current.take(3).map { TodoHomeProjectionPublisher.text(it.title, 100)
            .ifBlank { "未命名待办" } }
        var reminder = TodoHomeReminder("missing", null, "", 0)
        if (TodoReminders.optedIn(app) && TodoReminders.granted(app)) {
            val scheduled = active(snapshot()).asSequence().filter { it.completedAt == null && it.remind }
                .mapNotNull { task ->
                    val record = wire(task)
                    val at = record["scheduledFor"] as? Long
                    if (at != null && at > now &&
                        record["scheduleState"] in setOf("scheduled_exact", "scheduled_inexact")) task to at else null
                }.minByOrNull { it.second }
            if (scheduled != null) reminder = TodoHomeReminder("ready", scheduled.first.id,
                TodoHomeProjectionPublisher.text(scheduled.first.title, 100), scheduled.second)
        }
        return TodoHomeSummary("ready", current.size, overdue, titles, current.take(3).map { it.id }) to reminder
    }
    @Synchronized fun homeReminderIsCurrent(id: String, trigger: Long): Boolean {
        val item = scheduleSnapshot(id) ?: return false
        return item["completedAt"] == null && item["remind"] == true &&
            item["scheduledFor"] == trigger &&
            item["scheduleState"] in setOf("scheduled_exact", "scheduled_inexact")
    }

    /** Complete JSON snapshot: explicit user-reviewed restore only. */
    @Synchronized fun exportJson(): String = PortableTodoJson.encode(snapshot())
    @Synchronized fun restoreJson(raw: String, expectedRevision: String, confirmed: Boolean): Map<String, Any?> {
        if (!confirmed) fail("CONFIRMATION_REQUIRED")
        val existing = snapshot()
        if (existing.source.revision != expectedRevision) fail("STALE_REVISION")
        val incoming = try { PortableTodoJson.decode(raw) }
            catch (error: PortableTodoRejected) { fail(error.code) }
        if (!incoming.source.complete || incoming.source.origin != "file_primary")
            fail("UNSUPPORTED_RESTORE_SOURCE")
        validateFileDigest(incoming)
        if (incoming.snapshotId != existing.snapshotId && existing.tasks.isNotEmpty())
            fail("RESTORE_IDENTITY_CONFLICT")
        val previousById = existing.tasks.associateBy { it.id }
        for (task in incoming.tasks) {
            val old = previousById[task.id] ?: continue
            if (old.deletedAt != null && task.deletedAt == null)
                fail("RESTORE_TOMBSTONE_RESURRECTION")
        }
        // Never decrease source generation or trust the imported source hash.
        commit(existing, incoming.copy(snapshotId = existing.snapshotId), redact = true)
        return mapOf("restored" to true, "taskCount" to incoming.tasks.count { it.deletedAt == null })
    }

    /**
     * Explicit second-level disaster recovery ONLY when the primary file is
     * structurally invalid, unreadable as UTF-8, or has a broken digest.
     * The full original bytes are durably quarantined and verified BEFORE
     * replacing the authority. Never called by ordinary import or startup.
     */
    @Synchronized fun recoverCorruptJson(raw: String, confirmed: Boolean): Map<String, Any?> {
        if (!confirmed) fail("CONFIRMATION_REQUIRED")
        if (!hasPrimaryFile()) fail("RECOVERY_REQUIRES_DAMAGED_FILE")
        val failure = runCatching { snapshot() }.exceptionOrNull()
            ?: fail("RECOVERY_REQUIRES_DAMAGED_FILE")
        if (failure !is TodoRejected ||
            (failure.code == "TASK_FILE_UNAVAILABLE" || failure.code == "TASK_WRITE_UNCERTAIN"))
            fail("RECOVERY_SOURCE_NOT_VERIFIED")
        val damaged = try { file.readFully() } catch (_: Exception) {
            fail("RECOVERY_SOURCE_UNREADABLE")
        }
        if (damaged.isEmpty() || damaged.size > 16 * 1024 * 1024)
            fail("RECOVERY_SOURCE_SIZE_INVALID")
        val imported = try { PortableTodoJson.decode(raw) }
            catch (error: PortableTodoRejected) { fail(error.code) }
        if (imported.source.origin != "file_primary" || !imported.source.complete)
            fail("UNSUPPORTED_RESTORE_SOURCE")
        validateFileDigest(imported)
        val evidenceDir = File(directory, "recovery")
        if (!evidenceDir.isDirectory && !evidenceDir.mkdirs())
            fail("RECOVERY_EVIDENCE_DIRECTORY_FAILED")
        val name = "corrupt-" + PortableTodoRules.sha256(damaged) + ".json"
        val evidencePath = File(evidenceDir, name)
        if (!evidencePath.exists()) {
            if ((evidenceDir.listFiles()?.size ?: 8) >= 8)
                fail("RECOVERY_EVIDENCE_LIMIT")
            val evidence = AtomicFile(evidencePath)
            val stream = try { evidence.startWrite() } catch (_: Exception) {
                fail("RECOVERY_EVIDENCE_WRITE_FAILED")
            }
            try {
                stream.write(damaged)
                evidence.finishWrite(stream)
            } catch (_: Exception) {
                evidence.failWrite(stream)
                fail("RECOVERY_EVIDENCE_WRITE_FAILED")
            }
        }
        if (!evidencePath.isFile || !evidencePath.readBytes().contentEquals(damaged))
            fail("RECOVERY_EVIDENCE_MISMATCH")
        if (!file.readFully().contentEquals(damaged))
            fail("RECOVERY_SOURCE_CHANGED")
        // Destroy disposable alarm state before any recovered identity can run.
        // Old enqueued PendingIntents must fail their generation lookup.
        for (id in knownScheduleIds()) runCatching { TodoReminders.cancel(app, id) }
        if (!ledger.edit().clear().commit()) fail("RECOVERY_ALARM_FENCE_FAILED")
        // Fresh aggregate identity + revision 1. No legacy authority is copied.
        val recoveredBase = empty().copy(snapshotId = UUID.randomUUID().toString())
        commit(recoveredBase, imported.copy(snapshotId = recoveredBase.snapshotId), redact = true)
        return mapOf("recovered" to true, "evidenceName" to name,
            "taskCount" to imported.tasks.count { it.deletedAt == null })
    }

    /** Old test fixture calls close(); no handles or SQLite connection to retain. */
    fun close() = Unit
}
