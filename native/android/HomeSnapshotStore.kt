package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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

/** Projection supplied only by explicit Flutter workspace operations.
 * Home never derives todo/memo state from ContentBridge or a second database.
 */
internal data class HomeTodoSummary(
    val status: String, val incompleteCount: Int, val overdueCount: Int,
    val upcoming: List<String>,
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
) {
    // A lost deletion/SAF revoke event must not leave a permanently authoritative card.
    fun isStaleAt(nowMs: Long): Boolean =
        nowMs < updatedAt || nowMs - updatedAt >= 24L * 60L * 60L * 1000L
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
        fields(raw, "schemaVersion", "updatedAt", "todo", "nextReminder", "memos")
        require(number(raw["schemaVersion"]) == 1L)
        val updated = number(raw["updatedAt"])
        require(updated > 0)
        val t = raw["todo"] as? Map<*, *> ?: throw IllegalArgumentException("todo missing")
        fields(t, "status", "incompleteCount", "overdueCount", "upcoming")
        val todoStatus = state(t["status"])
        val incomplete = number(t["incompleteCount"])
        val overdue = number(t["overdueCount"])
        require(incomplete in 0L..1_000_000L && overdue in 0L..incomplete)
        val lines = t["upcoming"] as? List<*> ?: throw IllegalArgumentException("upcoming missing")
        require(lines.size <= 3)
        val titles = lines.map { text(it, 100, false) }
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
        return HomeFocusSummary(updated,
            HomeTodoSummary(todoStatus, incomplete.toInt(), overdue.toInt(), titles),
            HomeReminderSummary(reminderStatus, reminderId, reminderTitle, dueAt), memos)
    }

    fun toJson(snapshot: HomeFocusSummary): JSONObject = JSONObject()
        .put("schemaVersion", 1).put("updatedAt", snapshot.updatedAt)
        .put("todo", JSONObject().put("status", snapshot.todo.status)
            .put("incompleteCount", snapshot.todo.incompleteCount)
            .put("overdueCount", snapshot.todo.overdueCount)
            .put("upcoming", JSONArray(snapshot.todo.upcoming)))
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

    data class Data(
        val rss: String,
        val lastUpdate: Long,
        val infoCards: List<HomeInfoCardSummary> = emptyList(),
        val focus: HomeFocusSummary? = null,
    )

    fun read(context: Context): Data {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return Data(
            rss = p.getString("rss", "").orEmpty().take(200),
            lastUpdate = p.getLong("lastUpdate", 0L),
            infoCards = decodeInfoCards(p.getString(INFO_CARDS, null)),
            focus = decodeFocus(p.getString(FOCUS_CARDS, null)),
        )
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

    /** Called by a user-opened workspace only. Invalid input leaves existing data intact. */
    fun updateFocusCards(context: Context, raw: Map<*, *>) {
        val parsed = HomeFocusSnapshotPolicy.fromWire(raw)
        val encoded = HomeFocusSnapshotPolicy.toJson(parsed).toString()
        require(encoded.length <= 8192) { "focus snapshot too large" }
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString(FOCUS_CARDS, encoded).apply()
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
