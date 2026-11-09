package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Browser-only history; its SharedPreferences are never accessed by RouterEntry.
 * The user can clear it explicitly from the browser toolbar.
 */
internal class BrowserHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("omniflow_browser_history_b1", Context.MODE_PRIVATE)

    data class Entry(val url: String, val title: String, val visitedAt: Long)
    @Volatile var loadError: String? = null
        private set

    fun list(): List<Entry> {
        return try {
            val text = prefs.getString("pages", null) ?: run { loadError = null; return emptyList() }
            require(text.length <= 512 * 1024) { "history too large" }
            val records = JSONArray(text)
            require(records.length() <= 100) { "history item limit" }
            loadError = null
            buildList {
                for (index in 0 until records.length().coerceAtMost(100)) {
                    val item = records.getJSONObject(index)
                    val url = item.getString("url")
                    require(BrowserUrlPolicy.isNetworkUrl(url))
                    add(Entry(
                        url = url,
                        title = item.getString("title").ifBlank { url },
                        visitedAt = item.getLong("at")
                    ))
                }
            }
        } catch (_: Exception) {
            loadError = "历史记录暂不可读；原数据保留，暂停写入"
            emptyList()
        }
    }

    fun record(url: String, title: String) {
        if (!BrowserUrlPolicy.isNetworkUrl(url)) return
        val history = list().toMutableList()
        if (loadError != null) return
        history.removeAll { it.url == url }
        history.add(0, Entry(url, title.ifBlank { url }.take(200), System.currentTimeMillis()))
        val array = JSONArray()
        for (record in history.take(100)) {
            array.put(JSONObject().apply {
                put("url", record.url)
                put("title", record.title)
                put("at", record.visitedAt)
            })
        }
        prefs.edit().putString("pages", array.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove("pages").apply()
        loadError = null
    }
}
