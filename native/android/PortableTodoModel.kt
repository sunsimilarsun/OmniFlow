package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** S04 B1: portable domain data ONLY; never opens SQLite, SAF, Calendar Provider or AlarmManager. */
internal class PortableTodoRejected(val code: String) : IllegalArgumentException(code)

internal data class PortableTodoSource(
    val origin: String, // legacy_sqlite_v1 | file_primary
    val revision: String, // opaque source-wide snapshot revision; NOT alarm generation
    val sha256: String, // source-consistent snapshot hash, NOT JSON document hash
    val complete: Boolean
)

internal data class PortableTodoList(
    val id: String, val title: String, val sortOrder: Long, val createdAt: Long
)

internal data class PortableTodoTask(
    val id: String,
    val title: String,
    val detail: String,
    val listId: String = "inbox",
    val tags: List<String> = emptyList(),
    val priority: Int = 1,
    val completedAt: Long? = null,
    val dueDate: String? = null,
    val dueTime: String? = null,
    val zone: String = "Etc/UTC",
    val repeatRule: String = "",
    val parentId: String? = null, // subtask parent, NOT recurring occurrence predecessor
    val linkedContentItemId: String? = null,
    val remind: Boolean = false,
    val snoozeUntil: Long? = null, // user-visible snooze intent, not an Alarm receipt
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Long,
    val sortOrder: Long? = null, // missing from legacy todo_items table
    val generatedFromId: String? = null,
    val nextOccurrenceId: String? = null,
    val seriesId: String? = null,
    val deletedAt: Long? = null
)

internal data class PortableTodoSnapshot(
    val schemaVersion: Int = 1,
    val snapshotId: String,
    val capturedAt: Long,
    val source: PortableTodoSource,
    val lists: List<PortableTodoList>,
    val tasks: List<PortableTodoTask>
)

internal data class PortableTodoTitle(
    val id: String, val title: String, val dueDate: String?, val completed: Boolean
) {
    val openTarget: String get() = "omniflow://todo/open/" + id
}

internal object PortableTodoRules {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val day = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val clock = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    private val digestPattern = Regex("[0-9a-f]{64}")
    private val zones: Set<String> by lazy { TimeZone.getAvailableIDs().toSet() }
    private fun reject(code: String): Nothing = throw PortableTodoRejected(code)
    private fun id(value: String) {
        if (!uuid.matches(value) || runCatching { UUID.fromString(value).toString() }.getOrNull() != value)
            reject("INVALID_UUID")
    }
    private fun safeString(s: String, max: Int, allowBlank: Boolean = true) {
        if (s.length > max || (!allowBlank && s.isBlank()) || '\u0000' in s) reject("INVALID_TEXT")
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            if (Character.isHighSurrogate(c)) {
                if (i == s.length || !Character.isLowSurrogate(s[i++])) reject("INVALID_UNICODE")
            } else if (Character.isLowSurrogate(c)) reject("INVALID_UNICODE")
        }
    }
    private fun validDate(date: String) {
        if (!day.matches(date)) reject("INVALID_DATE")
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        if (runCatching { parser.parse(date) }.getOrNull() == null) reject("INVALID_DATE")
    }
    private fun millis(date: String, time: String): Long {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.ROOT).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return parser.parse(date + "T" + time)?.time ?: reject("INVALID_LOCAL_TIME")
    }

    /**
     * Find all instants matching wall time. A DST gap has zero, a fall-back
     * overlap has two. Do not silently choose an absent legacy offset.
     */
    fun wallClockInstants(date: String, time: String, zone: String): List<Long> {
        validDate(date)
        if (!clock.matches(time)) reject("INVALID_TIME")
        if (zone !in zones) reject("INVALID_ZONE")
        val tz = TimeZone.getTimeZone(zone)
        val wall = millis(date, time)
        val possibleOffsets = (-48..48 step 6)
            .map { tz.getOffset(wall + it * 3_600_000L) }.toSet()
        val dateParts = date.split("-").map(String::toInt)
        val timeParts = time.split(":").map(String::toInt)
        return possibleOffsets.map { wall - it }.distinct().filter { instant ->
            val c = Calendar.getInstance(tz).apply { timeInMillis = instant }
            c.get(Calendar.YEAR) == dateParts[0] && c.get(Calendar.MONTH) + 1 == dateParts[1] &&
                c.get(Calendar.DAY_OF_MONTH) == dateParts[2] &&
                c.get(Calendar.HOUR_OF_DAY) == timeParts[0] &&
                c.get(Calendar.MINUTE) == timeParts[1]
        }.sorted()
    }

    fun validate(snapshot: PortableTodoSnapshot): PortableTodoSnapshot {
        if (snapshot.schemaVersion != 1) reject("UNSUPPORTED_SCHEMA")
        id(snapshot.snapshotId)
        if (snapshot.capturedAt < 0) reject("INVALID_TIMESTAMP")
        if (snapshot.source.origin !in setOf("legacy_sqlite_v1", "file_primary"))
            reject("INVALID_ORIGIN")
        safeString(snapshot.source.revision, 128, false)
        if (!digestPattern.matches(snapshot.source.sha256)) reject("INVALID_SOURCE_HASH")
        if (snapshot.lists.size > 1000 || snapshot.tasks.size > 50_000)
            reject("TOO_MANY_RECORDS")
        val listIds = mutableSetOf<String>("inbox")
        for (list in snapshot.lists) {
            id(list.id)
            if (!listIds.add(list.id)) reject("DUPLICATE_LIST_ID")
            safeString(list.title, 60, false)
            if (list.createdAt < 0) reject("INVALID_TIMESTAMP")
        }
        val byId = mutableMapOf<String, PortableTodoTask>()
        for (t in snapshot.tasks) {
            id(t.id)
            if (t.id in listIds || byId.put(t.id, t) != null) reject("DUPLICATE_TASK_ID")
            safeString(t.title, 160, false)
            safeString(t.detail, 12_000)
            if (t.tags.size > 12 || t.tags.size != t.tags.distinct().size) reject("INVALID_TAGS")
            t.tags.forEach { safeString(it, 24, false) }
            if (t.listId !in listIds) reject("MISSING_LIST")
            if (t.priority !in 0..3) reject("INVALID_PRIORITY")
            if (t.createdAt < 0 || t.updatedAt < 0 ||
                (t.completedAt != null && t.completedAt < 0) ||
                (t.deletedAt != null && t.deletedAt < 0) ||
                (t.snoozeUntil != null && t.snoozeUntil < 0)) reject("INVALID_TIMESTAMP")
            if (t.revision < 1) reject("INVALID_REVISION")
            if (t.zone !in zones) reject("INVALID_ZONE")
            if (t.dueDate != null) validDate(t.dueDate)
            if (t.dueTime != null) {
                if (t.dueDate == null) reject("TIME_REQUIRES_DATE")
                if (!clock.matches(t.dueTime)) reject("INVALID_TIME")
                if (wallClockInstants(t.dueDate, t.dueTime, t.zone).isEmpty()) reject("DST_GAP")
            }
            if (t.remind && (t.dueDate == null || t.dueTime == null))
                reject("REMINDER_NEEDS_TIME")
            if (t.repeatRule !in setOf("", "daily", "weekly", "monthly") ||
                (t.repeatRule.isNotEmpty() && t.dueDate == null)) reject("INVALID_REPEAT")
            for (link in listOf(t.parentId, t.linkedContentItemId,
                t.generatedFromId, t.nextOccurrenceId, t.seriesId)) {
                if (link != null) id(link)
            }
        }
        for (task in snapshot.tasks) {
            task.parentId?.let {
                if (it !in byId) reject("MISSING_PARENT")
                // SQLite v1 validly allows cross-list parents; never reparent here.
            }
            task.generatedFromId?.let {
                val previous = byId[it] ?: reject("MISSING_OCCURRENCE_PARENT")
                if (previous.id == task.id || previous.nextOccurrenceId != task.id ||
                    previous.repeatRule.isEmpty() || previous.completedAt == null ||
                    previous.seriesId != task.seriesId)
                    reject("BROKEN_OCCURRENCE_CHAIN")
            }
            task.nextOccurrenceId?.let {
                val next = byId[it] ?: reject("MISSING_NEXT_OCCURRENCE")
                if (task.completedAt == null || task.repeatRule.isEmpty() ||
                    next.generatedFromId != task.id) reject("BROKEN_OCCURRENCE_CHAIN")
            }
            task.seriesId?.let {
                val root = byId[it] ?: reject("MISSING_SERIES_ROOT")
                if (root.generatedFromId != null) reject("INVALID_SERIES_ROOT")
            }
        }
        // Linear-time cycle validation: a long legacy parent chain must not
        // trigger an O(n^2) scan while opening a restored catalog.
        fun checkCycles(edge: (PortableTodoTask) -> String?) {
            val done = mutableSetOf<String>()
            for (start in byId.keys) {
                if (start in done) continue
                val visiting = mutableSetOf<String>()
                var current: String? = start
                while (current != null && current !in done) {
                    if (!visiting.add(current)) reject("REFERENCE_CYCLE")
                    current = edge(byId[current] ?: reject("MISSING_REFERENCE"))
                }
                done.addAll(visiting)
            }
        }
        checkCycles { it.parentId }
        checkCycles { it.generatedFromId }
        return snapshot
    }

    fun titleProjection(snapshot: PortableTodoSnapshot, limit: Int = 160): List<PortableTodoTitle> {
        if (limit !in 1..160) reject("INVALID_LIMIT")
        validate(snapshot)
        return snapshot.tasks.asSequence().filter { it.deletedAt == null }
            .sortedWith(compareBy<PortableTodoTask> { it.completedAt != null }
                .thenByDescending { it.updatedAt })
            .take(limit)
            .map { PortableTodoTitle(it.id, it.title, it.dueDate, it.completedAt != null) }
            .toList()
    }

    fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(data).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun sha256Utf8(text: String): String = sha256(text.toByteArray(StandardCharsets.UTF_8))
}

/** Converts exactly one TodoStore.mapRow payload. NOT a consistent full DB read. */
internal object PortableTodoLegacyRow {
    fun fromWire(row: Map<String, Any?>): PortableTodoTask {
        fun str(key: String): String = row[key] as? String
            ?: throw PortableTodoRejected("MISSING_" + key)
        fun number(key: String): Long = row[key] as? Long
            ?: throw PortableTodoRejected("MISSING_" + key)
        fun nullableNumber(key: String): Long? {
            if (!row.containsKey(key)) throw PortableTodoRejected("MISSING_" + key)
            val raw = row[key]
            if (raw == null) return null
            return raw as? Long ?: throw PortableTodoRejected("INVALID_" + key)
        }
        fun nullableString(key: String): String? {
            if (!row.containsKey(key)) throw PortableTodoRejected("MISSING_" + key)
            val raw = row[key]
            if (raw == null) return null
            return raw as? String ?: throw PortableTodoRejected("INVALID_" + key)
        }
        val tags = (row["tags"] as? List<*>)?.map {
            it as? String ?: throw PortableTodoRejected("INVALID_TAGS")
        } ?: throw PortableTodoRejected("MISSING_TAGS")
        val priority = number("priority")
        if (priority !in 0L..3L) throw PortableTodoRejected("INVALID_PRIORITY")
        return PortableTodoTask(
            id = str("id"), title = str("title"), detail = str("detail"),
            listId = str("listId"), tags = tags, priority = priority.toInt(),
            completedAt = nullableNumber("completedAt"), dueDate = nullableString("dueDate"),
            dueTime = nullableString("dueTime"), zone = str("zone"),
            repeatRule = str("repeatRule"), parentId = nullableString("parentId"),
            linkedContentItemId = nullableString("linkedContentItemId"),
            remind = row["remind"] as? Boolean
                ?: throw PortableTodoRejected("MISSING_remind"),
            snoozeUntil = nullableNumber("snoozeUntil"),
            createdAt = number("createdAt"), updatedAt = number("updatedAt"),
            revision = number("revision")
            // SQLite v1 does not persist sortOrder, recurrence ancestry, or tombstones.
        )
    }
}
