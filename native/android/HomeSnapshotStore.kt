package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class HomeProjectionStamp(val storeId: String, val generation: Long) {
    init { require(java.util.UUID.fromString(storeId).toString() == storeId && generation >= 0) }
}
internal data class HomeProjectionJournalState(val stamp: HomeProjectionStamp, val acknowledged: Long) {
    init { require(acknowledged in -1..stamp.generation) }
    val pending get() = acknowledged != stamp.generation
}
internal data class HomeProjectionFence(val instanceId: String, val epoch: Long)

internal data class HomeInfoCardSummary(
    val cardId: String,
    val sourceId: String,
    val title: String,
    val primary: String,
    val secondary: String,
    val status: String,
    val updatedAt: Long,
    val refreshMinutes: Int = 0,
) {
    fun isStaleAt(nowMs: Long): Boolean =
        status == "stale" ||
            (status == "ready" && refreshMinutes > 0 && updatedAt > 0 &&
                nowMs >= updatedAt &&
                nowMs - updatedAt >= refreshMinutes.toLong() * 60_000L)
}

internal object HomeInfoSnapshotPolicy {
    const val MAX_CARDS = 4

    fun fromWire(raw: List<Map<*, *>>): List<HomeInfoCardSummary> {
        require(raw.size <= MAX_CARDS) { "too many Home info cards" }
        return raw.map { item ->
            val updatedAt = (item["updatedAt"] as? Number)?.toLong()
                ?: throw IllegalArgumentException("missing updatedAt")
            require(updatedAt >= 0L) { "invalid updatedAt" }
            val status = text(item["status"], 16, "status", required = true)
            require(status == "ready" || status == "stale" || status == "missing") {
                "invalid status"
            }
            // Older persisted snapshots did not carry the TTL. Treat those
            // as manual-only rather than inventing a refresh interval.
            val rawMinutes = item["refreshMinutes"]
            val minutes = when {
                rawMinutes == null && !item.containsKey("refreshMinutes") -> 0
                rawMinutes is Int -> rawMinutes
                else -> throw IllegalArgumentException("invalid refreshMinutes")
            }
            require(minutes == 0 || minutes == 15 || minutes == 30 ||
                minutes == 60) { "unsupported refreshMinutes" }
            HomeInfoCardSummary(
                cardId = text(item["cardId"], 90, "cardId", required = true),
                sourceId = text(item["sourceId"], 90, "sourceId", required = true),
                title = text(item["title"], 80, "title", required = true),
                primary = text(item["primary"], 120, "primary"),
                secondary = text(item["secondary"], 120, "secondary"),
                status = status,
                updatedAt = updatedAt,
                refreshMinutes = minutes,
            )
        }
    }

    private fun text(raw: Any?, limit: Int, field: String, required: Boolean = false): String {
        val value = raw as? String
            ?: throw IllegalArgumentException("missing $field")
        require(value.length <= limit) { "$field too long" }
        require(value.none { it.code < 32 || it.code == 127 }) {
            "$field contains control characters"
        }
        if (required) require(value.isNotBlank()) { "$field is blank" }
        return value
    }
}

/** Derived summaries supplied after real domain commits, never by Home first draw.
 * The source stores remain authoritative; this is a bounded presentation cache.
 */
internal data class HomeTodoSummary(
    val status: String, val incompleteCount: Int, val overdueCount: Int,
    val upcoming: List<String>,
    val itemIds: List<String> = emptyList(),
)
internal data class HomeReminderSummary(
    val status: String, val itemId: String?, val title: String, val dueAt: Long,
)
internal data class HomeMemoSummary(
    val itemId: String, val status: String, val title: String, val excerpt: String,
)
internal data class HomeFocusSummary(
    val updatedAt: Long,
    val todo: HomeTodoSummary,
    val nextReminder: HomeReminderSummary,
    val memos: List<HomeMemoSummary>,
    val todoUpdatedAt: Long = updatedAt,
    val memosUpdatedAt: Long = updatedAt,
    val todoDay: String = TodoStore.dayAt(todoUpdatedAt),
    val todoZone: String = java.util.TimeZone.getDefault().id,
) {
    // Cache freshness is separate from explicit deletion/revocation semantics.
    fun isStaleAt(nowMs: Long): Boolean =
        nowMs < updatedAt || nowMs - updatedAt >= 24L * 60L * 60L * 1000L
    fun isTodoStaleAt(nowMs: Long): Boolean = stale(todoUpdatedAt, nowMs) ||
        todoDay != TodoStore.dayAt(nowMs) || todoZone != java.util.TimeZone.getDefault().id
    fun isMemoStaleAt(nowMs: Long): Boolean = stale(memosUpdatedAt, nowMs)
    private fun stale(at: Long, now: Long): Boolean =
        at <= 0 || now < at || now - at >= 24L * 60L * 60L * 1000L
}

internal object HomeFocusSnapshotPolicy {
    const val MAX_MEMOS = 12
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val states = setOf("ready", "missing", "deleted", "permission_lost")
    private fun fields(raw: Map<*, *>, vararg names: String) {
        require(raw.keys == names.toSet()) { "unexpected Home focus fields" }
    }
    private fun number(raw: Any?): Long {
        require(raw is Int || raw is Long) { "Home focus integer required" }
        return (raw as Number).toLong()
    }
    private fun text(raw: Any?, limit: Int, blank: Boolean = true): String {
        val value = raw as? String ?: throw IllegalArgumentException("Home focus text required")
        require(value.length <= limit && value.none { it.code < 32 || it.code == 127 })
        if (!blank) require(value.isNotBlank())
        return value
    }
    private fun state(raw: Any?) = text(raw, 24, false).also { require(it in states) }
    private fun itemId(raw: Any?): String? {
        if (raw == null) return null
        return text(raw, 36, false).also { require(uuid.matches(it)) }
    }

    fun fromWire(raw: Map<*, *>): HomeFocusSummary {
        val version = number(raw["schemaVersion"])
        require(version == 1L || version == 2L)
        if (version == 1L)
            fields(raw, "schemaVersion", "updatedAt", "todo", "nextReminder", "memos")
        else fields(raw, "schemaVersion", "updatedAt", "todo", "nextReminder", "memos",
            "todoUpdatedAt", "memosUpdatedAt", "todoDay", "todoZone")
        val updated = number(raw["updatedAt"])
        require(updated > 0)
        val t = raw["todo"] as? Map<*, *> ?: throw IllegalArgumentException("todo missing")
        if (version == 1L) fields(t, "status", "incompleteCount", "overdueCount", "upcoming")
        else fields(t, "status", "incompleteCount", "overdueCount", "upcoming", "itemIds")
        val todoStatus = state(t["status"])
        val incomplete = number(t["incompleteCount"])
        val overdue = number(t["overdueCount"])
        require(incomplete in 0L..1_000_000L && overdue in 0L..incomplete)
        val lines = t["upcoming"] as? List<*> ?: throw IllegalArgumentException("upcoming missing")
        require(lines.size <= 3)
        val titles = lines.map { text(it, 100, false) }
        val ids = if (version == 1L) emptyList() else {
            val values = t["itemIds"] as? List<*> ?: throw IllegalArgumentException("todo IDs missing")
            // Legacy v1 has no exact IDs. It may remain visible, never guessed open.
            require(values.isEmpty() || values.size == titles.size)
            values.map { itemId(it) ?: throw IllegalArgumentException("todo ID missing") }
                .also { require(it.distinct().size == it.size) }
        }
        if (todoStatus != "ready") require(incomplete == 0L && overdue == 0L && titles.isEmpty())

        val r = raw["nextReminder"] as? Map<*, *> ?: throw IllegalArgumentException("reminder missing")
        fields(r, "status", "itemId", "title", "dueAt")
        val reminderStatus = state(r["status"])
        val reminderId = itemId(r["itemId"])
        val reminderTitle = text(r["title"], 100)
        val dueAt = number(r["dueAt"])
        if (reminderStatus == "ready") require(reminderId != null &&
            reminderTitle.isNotBlank() && dueAt > 0)
        else require(reminderTitle.isEmpty() && dueAt == 0L)

        val rawMemos = raw["memos"] as? List<*> ?: throw IllegalArgumentException("memos missing")
        require(rawMemos.size <= MAX_MEMOS)
        val memos = rawMemos.map { value ->
            val memo = value as? Map<*, *> ?: throw IllegalArgumentException("invalid memo")
            fields(memo, "itemId", "status", "title", "excerpt")
            val id = itemId(memo["itemId"]) ?: throw IllegalArgumentException("memo id missing")
            val status = state(memo["status"])
            val title = text(memo["title"], 100)
            val excerpt = text(memo["excerpt"], 140)
            if (status == "ready") require(title.isNotBlank())
            else require(title.isEmpty() && excerpt.isEmpty())
            HomeMemoSummary(id, status, title, excerpt)
        }
        require(memos.map { it.itemId }.distinct().size == memos.size)
        val todoAt = if (version == 1L) updated else number(raw["todoUpdatedAt"])
        val memosAt = if (version == 1L) updated else number(raw["memosUpdatedAt"])
        require(todoAt in 0..updated && memosAt in 0..updated)
        val todoDay = if (version == 1L) TodoStore.dayAt(todoAt) else text(raw["todoDay"], 10, false)
        val todoZone = if (version == 1L) java.util.TimeZone.getDefault().id
            else text(raw["todoZone"], 80, false)
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(todoDay))
        return HomeFocusSummary(updated,
            HomeTodoSummary(todoStatus, incomplete.toInt(), overdue.toInt(), titles, ids),
            HomeReminderSummary(reminderStatus, reminderId, reminderTitle, dueAt), memos,
            todoAt, memosAt, todoDay, todoZone)
    }

    fun toJson(snapshot: HomeFocusSummary): JSONObject = JSONObject()
        .put("schemaVersion", 2).put("updatedAt", snapshot.updatedAt)
        .put("todoUpdatedAt", snapshot.todoUpdatedAt).put("memosUpdatedAt", snapshot.memosUpdatedAt)
        .put("todoDay", snapshot.todoDay).put("todoZone", snapshot.todoZone)
        .put("todo", JSONObject().put("status", snapshot.todo.status)
            .put("incompleteCount", snapshot.todo.incompleteCount)
            .put("overdueCount", snapshot.todo.overdueCount)
            .put("upcoming", JSONArray(snapshot.todo.upcoming))
            .put("itemIds", JSONArray(snapshot.todo.itemIds)))
        .put("nextReminder", JSONObject().put("status", snapshot.nextReminder.status)
            .put("itemId", snapshot.nextReminder.itemId ?: JSONObject.NULL)
            .put("title", snapshot.nextReminder.title)
            .put("dueAt", snapshot.nextReminder.dueAt))
        .put("memos", JSONArray(snapshot.memos.map { memo ->
            JSONObject().put("itemId", memo.itemId).put("status", memo.status)
                .put("title", memo.title).put("excerpt", memo.excerpt)
        }))

    private fun jsonValue(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> value.keys().asSequence().associateWith { key ->
            jsonValue(value.get(key))
        }
        is JSONArray -> (0 until value.length()).map { jsonValue(value.get(it)) }
        else -> value
    }
    fun fromJson(text: String): HomeFocusSummary =
        fromWire(jsonValue(JSONObject(text)) as Map<*, *>)
}

internal object HomeSnapshotStore {
    private const val NAME = "omniflow_home_summary_v1"
    private const val INFO_CARDS = "infoCards"
    private const val FOCUS_CARDS = "focusCardsV1"
    private const val NATIVE_TODO = "nativeFocusTodoV2"
    private const val NATIVE_MEMOS = "nativeFocusMemosV2"
    private class Visibility {
        var instanceId: String? = null
        var epoch = 0L
        var verified: HomeProjectionStamp? = null
        var payload: HomeFocusSummary? = null
    }
    private val todoVisibility = Visibility()
    private val memoVisibility = Visibility()
    private val observers = java.util.concurrent.CopyOnWriteArraySet<android.content.SharedPreferences.OnSharedPreferenceChangeListener>()

    data class Data(
        val rss: String,
        val lastUpdate: Long,
        val infoCards: List<HomeInfoCardSummary> = emptyList(),
        val focus: HomeFocusSummary? = null,
        val todoSource: HomeProjectionStamp? = null,
        val memoSource: HomeProjectionStamp? = null,
        val todoVerified: Boolean = false,
        val memoVerified: Boolean = false,
    )

    @Synchronized fun read(context: Context): Data {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return Data(
            rss = p.getString("rss", "").orEmpty().take(200),
            lastUpdate = p.getLong("lastUpdate", 0L),
            infoCards = decodeInfoCards(p.getString(INFO_CARDS, null)),
            focus = decodeFocus(p.getString(FOCUS_CARDS, null)),
            todoSource = stamp(p, "todo"), memoSource = stamp(p, "memo"),
        )
    }

    private fun stamp(p: android.content.SharedPreferences, domain: String): HomeProjectionStamp? =
        runCatching {
            val id = p.getString("${domain}Store", null) ?: return@runCatching null
            HomeProjectionStamp(id, p.getLong("${domain}Generation", -1))
        }.getOrNull()

    /** First frame can use only this bounded cache. A new process/resume has no
     * verified lease; persisted ACK is never permission to show private titles.
     */
    @Synchronized fun forDisplay(data: Data): Data {
        val f = data.focus ?: return data
        val trustedTodo = todoVisibility.payload
        val trustedMemo = memoVisibility.payload
        val todoSafe = data.todoSource != null && todoVisibility.verified == data.todoSource &&
            trustedTodo != null && f.todo == trustedTodo.todo && f.nextReminder == trustedTodo.nextReminder &&
            f.todoUpdatedAt == trustedTodo.todoUpdatedAt && f.todoDay == trustedTodo.todoDay && f.todoZone == trustedTodo.todoZone
        val memoSafe = data.memoSource != null && memoVisibility.verified == data.memoSource &&
            trustedMemo != null && f.memos == trustedMemo.memos && f.memosUpdatedAt == trustedMemo.memosUpdatedAt
        return data.copy(todoVerified = todoSafe, memoVerified = memoSafe, focus = f.copy(
            todo = if (todoSafe) f.todo else HomeTodoSummary("missing", 0, 0, emptyList()),
            nextReminder = if (todoSafe) f.nextReminder else HomeReminderSummary("missing", null, "", 0),
            memos = if (memoSafe) f.memos else emptyList(),
            todoUpdatedAt = if (todoSafe) f.todoUpdatedAt else 0,
            memosUpdatedAt = if (memoSafe) f.memosUpdatedAt else 0))
    }

    @Synchronized fun suspendVisibility() {
        listOf(todoVisibility, memoVisibility).forEach { it.epoch++; it.verified = null; it.payload = null }
    }

    @Synchronized fun captureFence(todo: Boolean, instanceId: String): HomeProjectionFence {
        val visibility = if (todo) todoVisibility else memoVisibility
        if (visibility.instanceId != instanceId) {
            visibility.instanceId = instanceId; visibility.epoch++; visibility.verified = null; visibility.payload = null
        }
        return HomeProjectionFence(instanceId, visibility.epoch)
    }

    private fun matches(todo: Boolean, fence: HomeProjectionFence): Boolean {
        val visibility = if (todo) todoVisibility else memoVisibility
        return visibility.instanceId == fence.instanceId && visibility.epoch == fence.epoch
    }

    @Synchronized fun invalidateTodos(context: Context, redact: Boolean = false) = invalidate(context, true, redact)
    @Synchronized fun invalidateMemos(context: Context) = invalidate(context, false, true)
    private fun invalidate(context: Context, todo: Boolean, redact: Boolean) {
        val visibility = if (todo) todoVisibility else memoVisibility
        visibility.epoch++; visibility.verified = null; visibility.payload = null
        if (redact) runCatching {
            read(context).focus?.let { f -> persistFocus(context, if (todo)
                f.copy(todo = HomeTodoSummary("missing", 0, 0, emptyList()),
                    nextReminder = HomeReminderSummary("missing", null, "", 0))
                else f.copy(memos = emptyList())) }
        }
        // Signal also when disk write failed: the process lease is already gone.
        signal(context)
    }

    @Synchronized fun publishCandidate(context: Context, todo: Boolean, fence: HomeProjectionFence,
        source: HomeProjectionStamp, snapshot: HomeFocusSummary): Boolean {
        if (!matches(todo, fence)) return false
        val previous = read(context)
        val oldSource = if (todo) previous.todoSource else previous.memoSource
        if (oldSource?.storeId == source.storeId && oldSource.generation > source.generation) return false
        val old = previous.focus ?: emptyFocus(snapshot.updatedAt)
        val merged = if (todo) old.copy(updatedAt = maxOf(old.updatedAt, snapshot.updatedAt),
            todo = snapshot.todo, nextReminder = snapshot.nextReminder,
            todoUpdatedAt = snapshot.todoUpdatedAt, todoDay = snapshot.todoDay, todoZone = snapshot.todoZone)
        else old.copy(updatedAt = maxOf(old.updatedAt, snapshot.updatedAt),
            memos = snapshot.memos, memosUpdatedAt = snapshot.memosUpdatedAt)
        persistFocus(context, merged, nativeTodo = todo, nativeMemos = !todo,
            todoSource = if (todo) source else null, memoSource = if (todo) null else source)
        return true
    }

    @Synchronized fun verifyPublished(context: Context, todo: Boolean, fence: HomeProjectionFence,
        source: HomeProjectionStamp): Boolean {
        if (!matches(todo, fence)) return false
        val saved = read(context)
        if ((if (todo) saved.todoSource else saved.memoSource) != source) return false
        val payload = saved.focus ?: return false
        val visibility = if (todo) todoVisibility else memoVisibility
        visibility.verified = source
        // Bind to the verified immutable values, not just a restored counter.
        visibility.payload = payload.copy(todo = payload.todo.copy(
            upcoming = payload.todo.upcoming.toList(), itemIds = payload.todo.itemIds.toList()),
            memos = payload.memos.toList())
        signal(context)
        return true
    }

    private fun signal(context: Context) {
        runCatching {
            val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            observers.forEach { listener -> runCatching { listener.onSharedPreferenceChanged(prefs, FOCUS_CARDS) } }
        }
    }

    fun updateRss(context: Context, headlines: List<String>, whenMs: Long) {
        val safe = headlines.take(2).map { it.trim().take(90) }.joinToString("\n")
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("rss", safe).putLong("lastUpdate", whenMs).apply()
    }

    fun updateInfoCards(context: Context, raw: List<Map<*, *>>) {
        val cards = HomeInfoSnapshotPolicy.fromWire(raw)
        val encoded = JSONArray()
        for (card in cards) {
            encoded.put(JSONObject().apply {
                put("cardId", card.cardId)
                put("sourceId", card.sourceId)
                put("title", card.title)
                put("primary", card.primary)
                put("secondary", card.secondary)
                put("status", card.status)
                put("updatedAt", card.updatedAt)
                put("refreshMinutes", card.refreshMinutes)
            })
        }
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString(INFO_CARDS, encoded.toString())
            .apply()
    }

    /** Legacy workspace producer. Invalid input leaves existing data intact. */
    @Synchronized fun updateFocusCards(context: Context, raw: Map<*, *>) {
        val parsed = HomeFocusSnapshotPolicy.fromWire(raw)
        val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val prior = read(context).focus
        // An old Flutter full snapshot cannot remove native exact IDs or renew a
        // different domain's clock. Native ownership is recorded with its write.
        val todoOwned = prior != null && prefs.getBoolean(NATIVE_TODO, false)
        val memoOwned = prior != null && prefs.getBoolean(NATIVE_MEMOS, false)
        persistFocus(context, parsed.copy(updatedAt = maxOf(parsed.updatedAt, prior?.updatedAt ?: 0),
            todo = if (todoOwned) prior!!.todo else parsed.todo,
            nextReminder = if (todoOwned) prior!!.nextReminder else parsed.nextReminder,
            memos = if (memoOwned) prior!!.memos else parsed.memos,
            todoUpdatedAt = if (todoOwned) prior!!.todoUpdatedAt else parsed.todoUpdatedAt,
            memosUpdatedAt = if (memoOwned) prior!!.memosUpdatedAt else parsed.memosUpdatedAt,
            todoDay = if (todoOwned) prior!!.todoDay else parsed.todoDay,
            todoZone = if (todoOwned) prior!!.todoZone else parsed.todoZone))
    }

    @Synchronized fun updateTodoFocus(context: Context, todo: HomeTodoSummary,
        reminder: HomeReminderSummary, now: Long) {
        todoVisibility.verified = null
        todoVisibility.payload = null
        val prior = read(context).focus ?: emptyFocus(now)
        persistFocus(context, prior.copy(updatedAt = maxOf(now, prior.updatedAt),
            todo = todo, nextReminder = reminder, todoUpdatedAt = now,
            todoDay = TodoStore.dayAt(now), todoZone = java.util.TimeZone.getDefault().id), nativeTodo = true)
    }

    @Synchronized fun updateMemoFocus(context: Context, memos: List<HomeMemoSummary>, now: Long) {
        memoVisibility.verified = null
        memoVisibility.payload = null
        val prior = read(context).focus ?: emptyFocus(now)
        persistFocus(context, prior.copy(updatedAt = maxOf(now, prior.updatedAt),
            memos = memos, memosUpdatedAt = now), nativeMemos = true)
    }

    private fun emptyFocus(now: Long) = HomeFocusSummary(now,
        HomeTodoSummary("missing", 0, 0, emptyList()),
        HomeReminderSummary("missing", null, "", 0), emptyList(), 0, 0)

    private fun persistFocus(context: Context, parsed: HomeFocusSummary,
        nativeTodo: Boolean = false, nativeMemos: Boolean = false,
        todoSource: HomeProjectionStamp? = null, memoSource: HomeProjectionStamp? = null) {
        val encoded = HomeFocusSnapshotPolicy.toJson(parsed).toString()
        require(encoded.length <= 8192) { "focus snapshot too large" }
        // Validate the native projection with the same strict reader as persisted data.
        HomeFocusSnapshotPolicy.fromJson(encoded)
        val editor = context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString(FOCUS_CARDS, encoded)
        if (nativeTodo) editor.putBoolean(NATIVE_TODO, true)
        if (nativeMemos) editor.putBoolean(NATIVE_MEMOS, true)
        todoSource?.let { editor.putString("todoStore", it.storeId).putLong("todoGeneration", it.generation) }
        memoSource?.let { editor.putString("memoStore", it.storeId).putLong("memoGeneration", it.generation) }
        check(editor.commit()) { "focus snapshot write failed" }
    }

    fun observe(context: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener,
        enabled: Boolean) {
        val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (enabled) { observers.add(listener); prefs.registerOnSharedPreferenceChangeListener(listener) }
        else { observers.remove(listener); prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun decodeFocus(raw: String?): HomeFocusSummary? =
        if (raw.isNullOrBlank() || raw.length > 8192) null
        else runCatching { HomeFocusSnapshotPolicy.fromJson(raw) }.getOrNull()

    private fun decodeInfoCards(raw: String?): List<HomeInfoCardSummary> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            if (array.length() > HomeInfoSnapshotPolicy.MAX_CARDS) return emptyList()
            val wire = ArrayList<Map<*, *>>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: return emptyList()
                wire += mapOf(
                    "cardId" to item.optString("cardId", ""),
                    "sourceId" to item.optString("sourceId", ""),
                    "title" to item.optString("title", ""),
                    "primary" to item.optString("primary", ""),
                    "secondary" to item.optString("secondary", ""),
                    "status" to item.optString("status", ""),
                    "updatedAt" to item.optLong("updatedAt", -1L),
                    "refreshMinutes" to if (item.has("refreshMinutes"))
                        item.opt("refreshMinutes") else 0,
                )
            }
            HomeInfoSnapshotPolicy.fromWire(wire)
        } catch (_: Exception) {
            // Corrupt optional Home projection must not erase or block RSS/Home.
            emptyList()
        }
    }

    /** Run on the explicit Flutter workspace's cleanup worker, never Home/Router
     * first frame. Preserve rss, lastUpdate and unknown keys; commit is checked.
     * The old shared timestamp cannot safely be attributed to RSS or mail.
     */
    fun retireLegacyMail(context: Context): Boolean {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val committed = p.edit().remove("Gmail").remove("Outlook").commit()
        return committed && !p.contains("Gmail") && !p.contains("Outlook")
    }
}
