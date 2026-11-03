package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Opt-in local history. No keystroke collection, IPC, network or background capture. */
internal object SearchHistoryStore {
    private const val FILE = "search_history_v1.json"
    data class Snapshot(val enabled: Boolean = false, val epoch: Long = 0,
                        val rows: List<SearchPersonalPolicy.HistoryEntry> = emptyList())
    data class Ticket(val epoch: Long)

    private fun decode(raw: String): Snapshot {
        val json = JSONObject(raw)
        SearchValuePolicy.versionOne(json.get("version"))
        val enabled = json.get("enabled") as? Boolean ?: error("历史开关格式无效")
        val epoch = SearchValuePolicy.nonNegativeLong(json.get("epoch"), "历史版本")
        val list = json.getJSONArray("rows")
        require(list.length() <= SearchPersonalPolicy.MAX_HISTORY) { "历史记录数量异常" }
        val rows = (0 until list.length()).map { index ->
            val value = list.getJSONObject(index)
            val id = SearchValuePolicy.uuid(value.get("id"))
            val query = SearchValuePolicy.text(value.get("query"), "历史查询", 160)
            val usedAt = SearchValuePolicy.nonNegativeLong(value.get("usedAt"), "历史时间")
            SearchPersonalPolicy.HistoryEntry(id, query, usedAt)
        }
        require(rows.distinctBy { it.id }.size == rows.size) { "历史记录含重复身份" }
        require(enabled || rows.isEmpty()) { "历史开关与内容不一致，原文件未改动" }
        return Snapshot(enabled, epoch, rows)
    }
    private fun write(context: Context, snapshot: Snapshot) {
        val rows = JSONArray()
        snapshot.rows.forEach { rows.put(JSONObject().put("id", it.id).put("query", it.query).put("usedAt", it.usedAt)) }
        SearchAtomicFile.write(context, FILE, JSONObject().put("version", 1).put("enabled", snapshot.enabled)
            .put("epoch", snapshot.epoch).put("rows", rows).toString())
    }
    @Synchronized fun load(context: Context): Snapshot {
        val loaded = SearchAtomicFile.read(context, FILE)?.let(::decode) ?: Snapshot()
        val retained = SearchPersonalPolicy.trimHistory(loaded.rows, System.currentTimeMillis())
        if (retained == loaded.rows) return loaded
        // Expiration runs on access; there is no background timer or startup network request.
        return loaded.copy(rows = retained).also { write(context, it) }
    }
    @Synchronized fun setEnabled(context: Context, enabled: Boolean): Snapshot {
        val current = load(context)
        if (current.enabled == enabled) return current
        require(current.epoch < Long.MAX_VALUE) { "历史版本号异常" }
        return Snapshot(enabled, current.epoch + 1, if (enabled) current.rows else emptyList())
            .also { write(context, it) }
    }
    @Synchronized fun clear(context: Context): Snapshot {
        val current = load(context)
        require(current.epoch < Long.MAX_VALUE) { "历史版本号异常" }
        return current.copy(epoch = current.epoch + 1, rows = emptyList()).also { write(context, it) }
    }
    @Synchronized fun remove(context: Context, expected: SearchPersonalPolicy.HistoryEntry): Snapshot {
        val current = load(context)
        val found = current.rows.firstOrNull { it.id == expected.id } ?: return current
        require(found == expected) { "历史记录已变化，请刷新后重试" }
        require(current.epoch < Long.MAX_VALUE)
        return current.copy(epoch = current.epoch + 1, rows = current.rows - expected).also { write(context, it) }
    }
    @Synchronized fun importRows(context: Context, expected: Snapshot,
                                  incoming: List<SearchPersonalPolicy.HistoryEntry>) {
        val current = load(context)
        SearchImportPolicy.requireUnchanged(expected, current)
        require(current.enabled) { "历史当前关闭；请先明确启用，导入不会自动开启记录" }
        require(incoming.size <= SearchPersonalPolicy.MAX_HISTORY && current.epoch < Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        // Imported IDs are not live deletion handles. Existing rows take precedence at the cap.
        val additions = SearchPersonalPolicy.historyImportAdditions(current.rows, incoming, now)
            .map { it.copy(id = UUID.randomUUID().toString()) }
        write(context, current.copy(epoch = current.epoch + 1,
            rows = SearchPersonalPolicy.trimHistory(current.rows + additions, now)))
    }

    @Synchronized fun record(context: Context, ticket: Ticket, query: String) {
        if (!SearchPersonalPolicy.canRemember(query)) return
        val current = load(context)
        // A queued event cannot resurrect records after clear/delete/disable/re-enable.
        if (!SearchPersonalPolicy.acceptHistoryWrite(current.enabled, current.epoch, ticket.epoch)) return
        val now = System.currentTimeMillis()
        val entry = SearchPersonalPolicy.HistoryEntry(UUID.randomUUID().toString(), query.trim(), now)
        write(context, current.copy(rows = SearchPersonalPolicy.appendHistory(current.rows, entry, now)))
    }
}
