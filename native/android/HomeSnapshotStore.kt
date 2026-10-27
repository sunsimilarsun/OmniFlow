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

internal object HomeSnapshotStore {
    private const val NAME = "omniflow_home_summary_v1"
    private const val INFO_CARDS = "infoCards"

    data class Data(
        val rss: String,
        val lastUpdate: Long,
        val infoCards: List<HomeInfoCardSummary> = emptyList(),
    )

    fun read(context: Context): Data {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return Data(
            rss = p.getString("rss", "").orEmpty().take(200),
            lastUpdate = p.getLong("lastUpdate", 0L),
            infoCards = decodeInfoCards(p.getString(INFO_CARDS, null)),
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
