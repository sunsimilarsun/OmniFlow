package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/**
 * A bounded JSON-list owner shared by Browser history and bookmarks. No Android
 * dependency: persistence is supplied by each Browser-only SharedPreferences adapter.
 * Reads and mutations share one lock, including the load failure check. Unchanged
 * payloads (including corrupt payloads) are not reparsed on every search keystroke.
 */
internal class BrowserRecordCache<T>(
    private val maxItems: Int,
    private val maxJsonChars: Int,
    private val read: () -> String?,
    private val write: (String?) -> Unit,
    private val decode: (JSONObject) -> T,
    private val encode: (T) -> JSONObject
) {
    private data class Snapshot<T>(val raw: String?, val entries: List<T>, val error: String?)
    private var snapshot: Snapshot<T>? = null
    @Volatile var loadError: String? = null
        private set

    init { require(maxItems > 0 && maxJsonChars >= 2) }

    @Synchronized fun list(): List<T> {
        val raw = try { read() } catch (_: Exception) {
            loadError = "记录暂不可读；原数据保留，暂停写入"
            return emptyList()
        }
        val previous = snapshot
        if (previous != null && previous.raw == raw) {
            loadError = previous.error
            return previous.entries
        }
        val next = try {
            if (raw == null) Snapshot<T>(null, emptyList(), null)
            else {
                require(raw.length <= maxJsonChars) { "record payload limit" }
                val values = JSONArray(raw)
                require(values.length() <= maxItems) { "record item limit" }
                val entries = ArrayList<T>(values.length())
                for (index in 0 until values.length()) entries += decode(values.getJSONObject(index))
                Snapshot(raw, immutable(entries), null)
            }
        } catch (_: Exception) {
            Snapshot<T>(raw, emptyList(), "记录暂不可读；原数据保留，暂停写入")
        }
        snapshot = next
        loadError = next.error
        return next.entries
    }

    /**
     * History may evict oldest entries from the tail. Bookmarks instead reject
     * over-budget edits before persistence, so a user's saved entries are never
     * silently removed. URLs and query parameters are never truncated.
     */
    @Synchronized fun mutate(trimOldest: Boolean, transform: (List<T>) -> List<T>): List<T> {
        val current = list()
        check(loadError == null) { loadError ?: "记录不可写" }
        val requested = transform(current)
        if (!trimOldest) require(requested.size <= maxItems) { "记录数量超过上限；原记录未修改" }
        val next = (if (trimOldest) requested.take(maxItems) else requested).toMutableList()
        val rows = next.map { encode(it).toString() }.toMutableList()
        var total = 2L + rows.sumOf { it.length.toLong() } + (rows.size - 1).coerceAtLeast(0)
        if (trimOldest) {
            require(rows.isEmpty() || rows.first().length.toLong() + 2 <= maxJsonChars) {
                "新记录超过存储上限；原记录未修改"
            }
            while (total > maxJsonChars && rows.size > 1) {
                total -= rows.removeAt(rows.lastIndex).length + 1L
                next.removeAt(next.lastIndex)
            }
        }
        require(total <= maxJsonChars) { "记录存储空间已达上限；原记录未修改" }
        val encoded = rows.joinToString(separator = ",", prefix = "[", postfix = "]")
        val entries = immutable(next)
        if (encoded != snapshot?.raw) write(encoded)
        snapshot = Snapshot(encoded, entries, null)
        loadError = null
        return entries
    }

    @Synchronized fun clear() {
        write(null)
        snapshot = Snapshot(null, emptyList(), null)
        loadError = null
    }

    private fun immutable(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))
}
