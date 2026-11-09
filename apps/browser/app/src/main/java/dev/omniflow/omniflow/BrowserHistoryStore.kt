package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject

/**
 * Browser-only history; its SharedPreferences are never accessed by RouterEntry.
 * The user can clear it explicitly from the browser toolbar.
 */
internal class BrowserHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("omniflow_browser_history_b1", Context.MODE_PRIVATE)

    data class Entry(val url: String, val title: String, val visitedAt: Long)
    private val records = BrowserRecordCache(
        maxItems = 100, maxJsonChars = 512 * 1024,
        read = { prefs.getString("pages", null) },
        write = { text ->
            prefs.edit().apply { if (text == null) remove("pages") else putString("pages", text) }.apply()
        },
        decode = { item ->
            val url = item.getString("url")
            require(BrowserUrlPolicy.isNetworkUrl(url))
            Entry(url, item.getString("title").ifBlank { url }.take(200), item.getLong("at"))
        },
        encode = { entry: Entry -> JSONObject().put("url", entry.url)
            .put("title", entry.title).put("at", entry.visitedAt) }
    )
    val loadError: String? get() = records.loadError?.let { "历史记录暂不可读；原数据保留，暂停写入" }

    fun list(): List<Entry> = records.list()

    fun record(url: String, title: String) {
        if (!BrowserUrlPolicy.isNetworkUrl(url)) return
        // Automatic history recording must not crash page-finished callbacks.
        // A failed read or over-budget entry leaves the original payload untouched.
        runCatching {
            records.mutate(trimOldest = true) { current ->
                listOf(Entry(url, title.ifBlank { url }.take(200), System.currentTimeMillis())) +
                    current.filterNot { it.url == url }
            }
        }
    }

    fun clear() {
        records.clear()
    }
}
