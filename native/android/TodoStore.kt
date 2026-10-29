package dev.omniflow.omniflow

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Separate private transactional task store; not B05 Room, ActionHub audit or external Documents. */
internal class TodoRejected(val code: String) : IllegalArgumentException(code)

/** Read-only, body-free title projection for the native Router's on-demand search. */
internal data class TodoTitleCandidate(
    val id: String, val title: String, val completed: Boolean, val dueDate: String?
)

internal class TodoStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "omniflow_tasks.db", null, 2) {
    private val app = context.applicationContext
    internal val homeProjectionInstanceId = UUID.randomUUID().toString()
    companion object {
        @Volatile private var instance: TodoStore? = null
        fun get(context: Context): TodoStore = instance ?: synchronized(this) {
            instance ?: TodoStore(context).also { instance = it }
        }
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val date = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val time = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
        private val repeats = setOf("", "daily", "weekly", "monthly")
        const val INBOX = "inbox"
        fun validId(input: Any?): String {
            val value = input as? String ?: throw TodoRejected("INVALID_ID")
            if (!uuid.matches(value)) throw TodoRejected("INVALID_ID")
            return try { UUID.fromString(value).toString() }
                catch (_: Exception) { throw TodoRejected("INVALID_ID") }
        }
        fun localDay(): String = dayAt(System.currentTimeMillis())
        fun dayAt(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now)
        fun shiftDay(value: String, repeat: String, today: String = localDay()): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }
            val c = Calendar.getInstance().apply { time = formatter.parse(value)!! }
            var steps = 0
            do {
                c.add(when (repeat) { "weekly" -> Calendar.WEEK_OF_YEAR
                    "monthly" -> Calendar.MONTH
                    else -> Calendar.DAY_OF_MONTH }, 1)
                ++steps
            } while (formatter.format(c.time) <= today && steps < 400)
            return formatter.format(c.time)
        }
        /** The chosen IANA zone is stable through travel; reject DST gaps, do not silently shift. */
        fun dueMillis(day: String, hour: String, zone: String): Long {
            val tz = TimeZone.getTimeZone(zone)
            if (zone !in TimeZone.getAvailableIDs().toSet()) throw TodoRejected("INVALID_ZONE")
            val parts = day.split("-").map { it.toInt() }
            val clock = hour.split(":").map { it.toInt() }
            val c = Calendar.getInstance(tz).apply {
                isLenient = false
                clear()
                set(parts[0], parts[1] - 1, parts[2], clock[0], clock[1], 0)
            }
            val value = try { c.timeInMillis } catch (_: IllegalArgumentException) {
                throw TodoRejected("INVALID_LOCAL_TIME")
            }
            // Some zones resolve spring DST gaps instead of rejecting them.
            val check = Calendar.getInstance(tz).apply { timeInMillis = value }
            if (check.get(Calendar.YEAR) != parts[0] ||
                check.get(Calendar.MONTH) != parts[1] - 1 ||
                check.get(Calendar.DAY_OF_MONTH) != parts[2] ||
                check.get(Calendar.HOUR_OF_DAY) != clock[0] ||
                check.get(Calendar.MINUTE) != clock[1]) throw TodoRejected("INVALID_LOCAL_TIME")
            return value
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE todo_lists (
            id TEXT NOT NULL PRIMARY KEY,
            title TEXT NOT NULL,
            sort_order INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE todo_items (
            id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '',
            list_id TEXT NOT NULL DEFAULT 'inbox',
            tags_json TEXT NOT NULL DEFAULT '[]',
            priority INTEGER NOT NULL DEFAULT 1 CHECK(priority BETWEEN 0 AND 3),
            completed_at INTEGER, due_date TEXT, due_time TEXT, due_zone TEXT,
            repeat_rule TEXT NOT NULL DEFAULT '', parent_id TEXT,
            linked_content_item_id TEXT, remind_enabled INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
            revision INTEGER NOT NULL DEFAULT 1
        )""")
        db.execSQL("""CREATE TABLE todo_schedule (
            item_id TEXT NOT NULL PRIMARY KEY REFERENCES todo_items(id) ON DELETE CASCADE,
            item_revision INTEGER NOT NULL, trigger_at INTEGER, snooze_until INTEGER,
            state TEXT NOT NULL, updated_at INTEGER NOT NULL
        )""")
        db.execSQL("CREATE INDEX todo_due_idx ON todo_items(completed_at, due_date, due_time)")
        db.execSQL("CREATE INDEX todo_list_idx ON todo_items(list_id, completed_at)")
        db.execSQL("CREATE INDEX todo_parent_idx ON todo_items(parent_id)")
        createHomeJournal(db)
    }
    override fun onConfigure(db: SQLiteDatabase) { super.onConfigure(db); db.setForeignKeyConstraintsEnabled(true) }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 1 && newVersion == 2) createHomeJournal(db)
        else throw IllegalStateException("Todo DB migration required: $oldVersion -> $newVersion")
    }
    private fun createHomeJournal(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE todo_home_projection_journal (
            slot INTEGER NOT NULL PRIMARY KEY CHECK(slot=1), store_id TEXT NOT NULL,
            generation INTEGER NOT NULL CHECK(generation>=0),
            acknowledged_generation INTEGER NOT NULL CHECK(acknowledged_generation>=-1
                AND acknowledged_generation<=generation))""")
        db.execSQL("INSERT INTO todo_home_projection_journal VALUES (1,?,0,-1)",
            arrayOf(UUID.randomUUID().toString()))
    }

    @Synchronized internal fun homeJournal(): HomeProjectionJournalState =
        readableDatabase.rawQuery("SELECT store_id,generation,acknowledged_generation FROM todo_home_projection_journal WHERE slot=1", null).use {
            check(it.moveToFirst()) { "Home journal missing" }
            HomeProjectionJournalState(HomeProjectionStamp(it.getString(0), it.getLong(1)), it.getLong(2))
        }

    @Synchronized internal fun acknowledgeHome(stamp: HomeProjectionStamp): Boolean =
        writableDatabase.compileStatement("""UPDATE todo_home_projection_journal
            SET acknowledged_generation=? WHERE slot=1 AND store_id=? AND generation=?""").use {
            it.bindLong(1, stamp.generation); it.bindString(2, stamp.storeId)
            it.bindLong(3, stamp.generation); it.executeUpdateDelete() == 1
        }

    private fun <T> mutate(redact: Boolean = false, block: (SQLiteDatabase) -> T): T {
        runCatching { OptionalFeaturePorts.homeOrNull(app)?.invalidateTodos(app, redact) }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block(db)
            val advanced = db.compileStatement("""UPDATE todo_home_projection_journal
                SET generation=generation+1 WHERE slot=1 AND generation<9223372036854775807""").use {
                it.executeUpdateDelete()
            }
            if (advanced != 1) throw TodoRejected("HOME_GENERATION_EXHAUSTED")
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }
    private fun fail(code: String): Nothing = throw TodoRejected(code)
    private fun string(value: Any?, name: String, max: Int, allowEmpty: Boolean = true): String {
        val s = value as? String ?: fail("INVALID_$name")
        if (s.length > max || !allowEmpty && s.trim().isEmpty() ||
            s.any { it == '\u0000' }) fail("INVALID_$name")
        var index = 0
        while (index < s.length) {
            val ch = s[index++]
            if (Character.isHighSurrogate(ch)) {
                if (index >= s.length || !Character.isLowSurrogate(s[index++])) fail("INVALID_UNICODE")
            } else if (Character.isLowSurrogate(ch)) fail("INVALID_UNICODE")
        }
        return s.trim()
    }
    private fun idOrNull(value: Any?): String? = if (value == null || value == "") null else validId(value)
    private fun long(value: Any?): Long = (value as? Number)?.toLong() ?: fail("INVALID_REVISION")
    private fun bool(value: Any?, name: String): Boolean = value as? Boolean ?: fail("INVALID_$name")

    private fun mapRow(c: Cursor): Map<String, Any?> {
        fun col(name: String) = c.getColumnIndexOrThrow(name)
        fun str(name: String): String? { val n=col(name); return if (c.isNull(n)) null else c.getString(n) }
        fun num(name: String): Long? { val n=col(name); return if (c.isNull(n)) null else c.getLong(n) }
        val tags = JSONArray(str("tags_json") ?: "[]")
        return mapOf(
            "id" to str("id"), "title" to str("title"), "detail" to str("detail"),
            "listId" to str("list_id"), "priority" to num("priority"),
            "tags" to (0 until tags.length()).map { tags.optString(it) },
            "completedAt" to num("completed_at"), "dueDate" to str("due_date"),
            "dueTime" to str("due_time"), "zone" to str("due_zone"),
            "repeatRule" to str("repeat_rule"), "parentId" to str("parent_id"),
            "linkedContentItemId" to str("linked_content_item_id"),
            "remind" to (num("remind_enabled") == 1L),
            "createdAt" to num("created_at"), "updatedAt" to num("updated_at"),
            "revision" to num("revision"), "scheduleState" to (str("schedule_state") ?: "off"),
            "scheduledFor" to num("trigger_at"), "snoozeUntil" to num("snooze_until")
        )
    }
    private val select = """SELECT t.*,s.state AS schedule_state,s.trigger_at,s.snooze_until
        FROM todo_items t LEFT JOIN todo_schedule s ON s.item_id=t.id"""
    private fun row(db: SQLiteDatabase, itemId: String): Map<String, Any?>? =
        db.rawQuery("$select WHERE t.id=?", arrayOf(itemId)).use {
            if (it.moveToFirst()) mapRow(it) else null
        }
    @Synchronized fun getItem(id: String): Map<String, Any?> =
        row(readableDatabase, validId(id)) ?: fail("NOT_FOUND")
    // Direct SQL title lookup remains source-backed over all tasks. Phonetic
    // fallback below is only a bounded projection, never a scan of task details.
    @Synchronized fun searchTitleCandidates(query: String, limit: Int): List<TodoTitleCandidate> {
        val needle = string(query, "SEARCH", 80, false)
        if (limit !in 1..40) fail("INVALID_LIMIT")
        val pattern = "%" + needle.replace("\\", "\\\\")
            .replace("%", "\\%").replace("_", "\\_") + "%"
        return titleRows(
            "WHERE title LIKE ? ESCAPE '\\' ORDER BY completed_at IS NOT NULL, updated_at DESC",
            arrayOf(pattern, limit.toString())
        )
    }

    /** Limited 160-row phonetic candidate pool: title, UUID and scheduling
     * metadata ONLY; no details, attachments or third-party app data. */
    @Synchronized fun recentTitleCandidates(limit: Int): List<TodoTitleCandidate> {
        if (limit !in 1..160) fail("INVALID_LIMIT")
        return titleRows(
            "ORDER BY completed_at IS NOT NULL, updated_at DESC",
            arrayOf(limit.toString())
        )
    }

    private fun titleRows(clause: String, args: Array<String>): List<TodoTitleCandidate> {
        val result = mutableListOf<TodoTitleCandidate>()
        readableDatabase.rawQuery(
            "SELECT id,title,completed_at,due_date FROM todo_items $clause LIMIT ?",
            args
        ).use { cursor ->
            while (cursor.moveToNext()) result += TodoTitleCandidate(
                id = cursor.getString(0),
                title = cursor.getString(1),
                completed = !cursor.isNull(2),
                dueDate = if (cursor.isNull(3)) null else cursor.getString(3)
            )
        }
        return result
    }

    @Synchronized fun pendingIds(): List<String> =
        readableDatabase.rawQuery(
            "SELECT id FROM todo_items WHERE completed_at IS NULL AND remind_enabled=1",
            null
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** Today's due and overdue tasks only; aggregate counts and three title/ID
     * rows, never task details. Undated/future tasks remain in the Todo workspace.
     */
    @Synchronized fun homeFocusSnapshot(now: Long): Pair<TodoHomeSummary, TodoHomeReminder> {
        val db = readableDatabase
        val today = dayAt(now)
        val hour = SimpleDateFormat("HH:mm", Locale.ROOT).format(now)
        val counts = db.rawQuery("""SELECT COUNT(*), COALESCE(SUM(CASE WHEN due_date < ? OR
            (due_date = ? AND due_time IS NOT NULL AND due_time < ?) THEN 1 ELSE 0 END), 0)
            FROM todo_items WHERE completed_at IS NULL AND due_date <= ?""",
            arrayOf(today, today, hour, today)).use { c ->
            c.moveToFirst(); c.getInt(0) to c.getInt(1)
        }
        val titles = mutableListOf<String>()
        val ids = mutableListOf<String>()
        db.rawQuery("""SELECT id,title FROM todo_items
            WHERE completed_at IS NULL AND due_date <= ?
            ORDER BY due_date, priority DESC, due_time, created_at, id LIMIT 3""",
            arrayOf(today)).use { c ->
            while (c.moveToNext()) {
                ids += c.getString(0)
                titles += TodoHomeProjectionPublisher.text(c.getString(1), 100).ifBlank { "未命名待办" }
            }
        }
        val todo = TodoHomeSummary("ready", counts.first, counts.second, titles, ids)
        var reminder = TodoHomeReminder("missing", null, "", 0)
        if (TodoReminders.optedIn(app) && TodoReminders.granted(app)) {
            db.rawQuery("""SELECT t.id,t.title,s.trigger_at FROM todo_items t
                INNER JOIN todo_schedule s ON s.item_id=t.id AND s.item_revision=t.revision
                WHERE t.completed_at IS NULL AND t.remind_enabled=1
                  AND s.state IN ('scheduled_exact','scheduled_inexact') AND s.trigger_at > ?
                ORDER BY s.trigger_at,t.id LIMIT 1""", arrayOf(now.toString())).use { c ->
                if (c.moveToFirst()) reminder = TodoHomeReminder("ready", c.getString(0),
                    TodoHomeProjectionPublisher.text(c.getString(1), 100).ifBlank { "待办提醒" }, c.getLong(2))
            }
        }
        return todo to reminder
    }

    @Synchronized fun homeReminderIsCurrent(id: String, trigger: Long): Boolean =
        readableDatabase.rawQuery("""SELECT 1 FROM todo_items t
            INNER JOIN todo_schedule s ON s.item_id=t.id AND s.item_revision=t.revision
            WHERE t.id=? AND t.completed_at IS NULL AND t.remind_enabled=1
              AND s.trigger_at=? AND s.state IN ('scheduled_exact','scheduled_inexact')""",
            arrayOf(validId(id), trigger.toString())).use { it.moveToFirst() }

    @Synchronized fun listItems(
        filter: String, search: String, listId: String?, limit: Int
    ): Map<String, Any?> {
        val terms = mutableListOf<String>()
        val args = mutableListOf<String>()
        val today = localDay()
        when (filter) {
            "pending" -> terms += "t.completed_at IS NULL"
            "today" -> { terms += "t.completed_at IS NULL AND t.due_date=?"; args += today }
            "overdue" -> {
                terms += "t.completed_at IS NULL AND (t.due_date<? OR " +
                    "(t.due_date=? AND t.due_time IS NOT NULL AND t.due_time<?))"
                args += today; args += today
                args += SimpleDateFormat("HH:mm", Locale.ROOT).format(System.currentTimeMillis())
            }
            "completed" -> terms += "t.completed_at IS NOT NULL"
            "important" -> terms += "t.priority>=3 AND t.completed_at IS NULL"
            "all" -> Unit
            else -> fail("INVALID_FILTER")
        }
        if (listId != null) {
            if (listId != INBOX) validId(listId)
            terms += "t.list_id=?"; args += listId
        }
        val q = search.trim()
        if (q.length > 120) fail("INVALID_SEARCH")
        if (q.isNotEmpty()) {
            terms += "(t.title LIKE ? ESCAPE '\\' OR t.detail LIKE ? ESCAPE '\\' OR t.tags_json LIKE ? ESCAPE '\\')"
            val term = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            repeat(3) { args += term }
        }
        val where = if (terms.isEmpty()) "" else " WHERE " + terms.joinToString(" AND ")
        val result = mutableListOf<Map<String, Any?>>()
        readableDatabase.rawQuery("$select$where ORDER BY t.completed_at IS NOT NULL, " +
            "t.priority DESC, t.due_date IS NULL, t.due_date, t.due_time, t.created_at DESC LIMIT ?",
            (args + (limit + 1).toString()).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) { result += mapRow(c) }
        }
        return mapOf("items" to result.take(limit), "hasMore" to (result.size > limit))
    }

    @Synchronized fun lists(): List<Map<String, Any?>> {
        val all = mutableListOf<Map<String, Any?>>(mapOf("id" to INBOX, "title" to "收件箱"))
        readableDatabase.rawQuery("SELECT id,title FROM todo_lists ORDER BY sort_order,created_at", null)
            .use { c -> while (c.moveToNext()) all += mapOf("id" to c.getString(0), "title" to c.getString(1)) }
        return all
    }
    private fun exists(db: SQLiteDatabase, id: String): Boolean =
        db.rawQuery("SELECT 1 FROM todo_items WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
    private fun validList(db: SQLiteDatabase, raw: Any?): String {
        val id = if (raw == null || raw == "") INBOX else raw as? String ?: fail("INVALID_LIST")
        if (id != INBOX) {
            val parsed = validId(id)
            if (!db.rawQuery("SELECT 1 FROM todo_lists WHERE id=?", arrayOf(parsed)).use { it.moveToFirst() }) fail("LIST_NOT_FOUND")
        }
        return id
    }
    private fun validParent(db: SQLiteDatabase, raw: Any?, itemId: String): String? {
        val parent = idOrNull(raw) ?: return null
        if (parent == itemId || !exists(db, parent)) fail("INVALID_PARENT")
        var cursor: String? = parent
        val seen = mutableSetOf<String>()
        while (cursor != null) {
            if (!seen.add(cursor) || cursor == itemId) fail("PARENT_CYCLE")
            val next = db.rawQuery("SELECT parent_id FROM todo_items WHERE id=?", arrayOf(cursor)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            cursor = next
        }
        return parent
    }
    private fun draft(db: SQLiteDatabase, data: Map<String, Any?>, id: String): ContentValues {
        val title = string(data["title"], "TITLE", 160, false)
        val detail = string(data["detail"] ?: "", "DETAIL", 12000)
        val priority = (data["priority"] as? Number)?.toInt() ?: 1
        if (priority !in 0..3) fail("INVALID_PRIORITY")
        val rawTags = data["tags"] ?: emptyList<String>()
        val items = rawTags as? List<*> ?: fail("INVALID_TAGS")
        if (items.size > 12) fail("INVALID_TAGS")
        val tags = items.map { string(it, "TAG", 24, false) }.distinct()
        val day = (data["dueDate"] as? String)?.takeIf { it.isNotEmpty() }
        val at = (data["dueTime"] as? String)?.takeIf { it.isNotEmpty() }
        if (day != null) {
            if (!date.matches(day) || try {
                SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient=false }.parse(day)
                false
            } catch (_: Exception) { true }) fail("INVALID_DATE")
        }
        if (at != null && (day == null || !time.matches(at))) fail("INVALID_TIME")
        val zone = (data["zone"] as? String)?.takeIf { it.isNotEmpty() }
            ?: TimeZone.getDefault().id
        if (zone !in TimeZone.getAvailableIDs().toSet()) fail("INVALID_ZONE")
        if (day != null && at != null) dueMillis(day, at, zone)
        val remind = data["remind"] == true
        if (remind && (day == null || at == null)) fail("REMINDER_NEEDS_TIME")
        val repeat = (data["repeatRule"] as? String).orEmpty()
        if (repeat !in repeats || repeat.isNotEmpty() && day == null) fail("INVALID_REPEAT")
        val linked = idOrNull(data["linkedContentItemId"])
        val parent = validParent(db, data["parentId"], id)
        return ContentValues().apply {
            put("title", title); put("detail", detail)
            put("list_id", validList(db, data["listId"]))
            put("tags_json", JSONArray(tags).toString())
            put("priority", priority); put("due_date", day); put("due_time", at)
            put("due_zone", zone); put("repeat_rule", repeat)
            put("parent_id", parent); put("linked_content_item_id", linked)
            put("remind_enabled", if (remind) 1 else 0)
        }
    }
    private fun tx(redact: Boolean = false, block: (SQLiteDatabase) -> Map<String, Any?>): Map<String, Any?> {
        val out = mutate(redact, block)
        // A failed/rolled-back transaction never publishes speculative state.
        runCatching { TodoHomeProjectionPublisher.publishTodos(app, this) }
        return out
    }
    @Synchronized fun create(data: Map<String, Any?>): Map<String, Any?> = tx { db ->
        val id = validId(data["id"])
        row(db, id)?.let { return@tx mapOf("item" to it, "alreadyExists" to true) }
        val values = draft(db, data, id).apply {
            put("id", id); put("created_at", System.currentTimeMillis())
            put("updated_at", System.currentTimeMillis()); put("revision", 1)
        }
        db.insertOrThrow("todo_items", null, values)
        mapOf("item" to row(db, id)!!)
    }
    @Synchronized fun edit(data: Map<String, Any?>): Map<String, Any?> = tx { db ->
        val id = validId(data["id"])
        val old = row(db, id) ?: fail("NOT_FOUND")
        if ((old["revision"] as Long) != long(data["expectedRevision"])) fail("STALE_REVISION")
        val values = draft(db, data, id).apply {
            put("revision", (old["revision"] as Long) + 1)
            put("updated_at", System.currentTimeMillis())
        }
        if (db.update("todo_items", values, "id=? AND revision=?",
                arrayOf(id, (old["revision"] as Long).toString())) != 1) fail("STALE_REVISION")
        db.delete("todo_schedule", "item_id=?", arrayOf(id))
        mapOf("item" to row(db, id)!!)
    }
    /** A completed recurring occurrence stays in history; a new UUID is the next occurrence. */
    private fun completeOne(db: SQLiteDatabase, raw: Map<String, Any?>): String? {
        val id = validId(raw["id"])
        val old = row(db, id) ?: fail("NOT_FOUND")
        if ((old["revision"] as Long) != long(raw["expectedRevision"])) fail("STALE_REVISION")
        val completed = raw["completed"] as? Boolean ?: fail("INVALID_COMPLETED")
        val now = System.currentTimeMillis()
        val v = ContentValues().apply {
            if (completed) put("completed_at", now) else putNull("completed_at")
            put("updated_at", now)
            put("revision", (old["revision"] as Long) + 1)
        }
        if (db.update("todo_items", v, "id=? AND revision=?",
                arrayOf(id, (old["revision"] as Long).toString())) != 1) fail("STALE_REVISION")
        db.delete("todo_schedule", "item_id=?", arrayOf(id))
        val repeat = old["repeatRule"] as String
        val day = old["dueDate"] as String?
        if (!completed || repeat.isEmpty() || day == null) return null
        val nextId = UUID.randomUUID().toString()
        val nextDay = shiftDay(day, repeat)
        val candidate = mapOf(
            "title" to old["title"], "detail" to old["detail"],
            "priority" to old["priority"], "tags" to old["tags"],
            "listId" to old["listId"], "dueDate" to nextDay,
            "dueTime" to old["dueTime"], "zone" to old["zone"],
            "repeatRule" to repeat, "parentId" to old["parentId"],
            "linkedContentItemId" to old["linkedContentItemId"],
            "remind" to old["remind"],
        )
        db.insertOrThrow("todo_items", null, draft(db, candidate, nextId).apply {
            put("id", nextId); put("created_at", now); put("updated_at", now); put("revision", 1)
        })
        return nextId
    }
    @Synchronized fun complete(data: Map<String, Any?>): Map<String, Any?> = tx(redact = true) { db ->
        val next = completeOne(db, data)
        mapOf("item" to row(db, validId(data["id"]))!!, "nextId" to next)
    }
    private fun deleteOne(db: SQLiteDatabase, data: Map<String, Any?>) {
        val id = validId(data["id"])
        val current = row(db, id) ?: fail("NOT_FOUND")
        if ((current["revision"] as Long) != long(data["expectedRevision"])) fail("STALE_REVISION")
        db.execSQL("UPDATE todo_items SET parent_id=NULL,revision=revision+1,updated_at=? WHERE parent_id=?",
            arrayOf(System.currentTimeMillis(), id))
        db.delete("todo_items", "id=? AND revision=?",
            arrayOf(id, (current["revision"] as Long).toString()))
    }
    @Synchronized fun delete(data: Map<String, Any?>): Map<String, Any?> = tx(redact = true) { db ->
        deleteOne(db, data); mapOf("deleted" to true)
    }
    @Synchronized fun batch(data: Map<String, Any?>): Map<String, Any?> = tx(redact = true) { db ->
        val action = data["action"] as? String ?: fail("INVALID_ACTION")
        if (action !in setOf("complete", "delete")) fail("INVALID_ACTION")
        val items = data["items"] as? List<*> ?: fail("INVALID_ITEMS")
        if (items.isEmpty() || items.size > 100) fail("INVALID_ITEMS")
        val ids = mutableSetOf<String>()
        val future = mutableListOf<String>()
        for (raw in items) {
            val item = (raw as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }
                ?: fail("INVALID_ITEMS")
            if (!ids.add(validId(item["id"]))) fail("DUPLICATE_ID")
            if (action == "delete") deleteOne(db, item)
            else completeOne(db, item + ("completed" to true))?.let { future += it }
        }
        mapOf("affectedIds" to ids.toList(), "nextIds" to future)
    }
    @Synchronized fun postpone(data: Map<String, Any?>): Map<String, Any?> = tx { db ->
        val id = validId(data["id"])
        val old = row(db, id) ?: fail("NOT_FOUND")
        if ((old["revision"] as Long) != long(data["expectedRevision"])) fail("STALE_REVISION")
        val source = (old["dueDate"] as String?)?.takeIf { it > localDay() } ?: localDay()
        val next = shiftDay(source, "daily", source)
        val values = ContentValues().apply {
            put("due_date", next); put("revision", (old["revision"] as Long) + 1)
            put("updated_at", System.currentTimeMillis())
        }
        db.update("todo_items", values, "id=?", arrayOf(id))
        db.delete("todo_schedule", "item_id=?", arrayOf(id))
        mapOf("item" to row(db, id)!!)
    }
    @Synchronized fun createList(data: Map<String, Any?>): Map<String, Any?> = tx { db ->
        val id = validId(data["id"])
        val title = string(data["title"], "LIST_TITLE", 60, false)
        db.insertOrThrow("todo_lists", null, ContentValues().apply {
            put("id", id); put("title", title)
            put("created_at", System.currentTimeMillis())
            put("sort_order", System.currentTimeMillis())
        })
        mapOf("id" to id, "title" to title)
    }
    @Synchronized fun deleteList(data: Map<String, Any?>): Map<String, Any?> = tx { db ->
        val id = validId(data["id"])
        db.execSQL("UPDATE todo_items SET list_id='inbox',revision=revision+1,updated_at=? WHERE list_id=?",
            arrayOf(System.currentTimeMillis(), id))
        if (db.delete("todo_lists", "id=?", arrayOf(id)) != 1) fail("LIST_NOT_FOUND")
        mapOf("deleted" to true)
    }
    @Synchronized fun scheduleSnapshot(id: String): Map<String, Any?>? = row(readableDatabase, validId(id))
    @Synchronized fun scheduleMark(id: String, rev: Long, whenMs: Long?, state: String, snooze: Long? = null) {
        if (!exists(readableDatabase, id)) return
        mutate(redact = state !in setOf("scheduled_exact", "scheduled_inexact")) { db ->
            check(db.insertWithOnConflict("todo_schedule", null, ContentValues().apply {
                put("item_id", id); put("item_revision", rev); put("trigger_at", whenMs)
                put("snooze_until", snooze); put("state", state)
                put("updated_at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        }
    }
    @Synchronized fun snooze(data: Map<String, Any?>): Map<String, Any?> {
        val id = validId(data["id"])
        val minutes = (data["minutes"] as? Number)?.toInt() ?: fail("INVALID_SNOOZE")
        if (minutes !in 1..1440) fail("INVALID_SNOOZE")
        val item = getItem(id)
        if (item["completedAt"] != null || item["remind"] != true) fail("NOT_REMINDABLE")
        val at = System.currentTimeMillis() + minutes * 60_000L
        scheduleMark(id, item["revision"] as Long, at, "pending", at)
        return mapOf("item" to getItem(id))
    }
    /** Atomically consume only the currently expected alarm generation; stale alarms are inert. */
    @Synchronized fun consumeAlarm(id: String, revision: Long, trigger: Long): Map<String, Any?>? {
        val item = row(readableDatabase, id)
        if (item == null || item["completedAt"] != null || item["remind"] != true ||
            item["revision"] != revision || item["scheduledFor"] != trigger ||
            item["scheduleState"] !in setOf("scheduled_exact", "scheduled_inexact")) return null
        return mutate(redact = true) { db ->
            db.execSQL("UPDATE todo_schedule SET state='fired',updated_at=? WHERE item_id=?",
                arrayOf(System.currentTimeMillis(), id))
            row(db, id)
        }
    }
}
