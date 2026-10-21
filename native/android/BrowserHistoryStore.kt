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

    fun list(): List<Entry> {
        val text = prefs.getString("pages", null) ?: return emptyList()
        return try {
            val records = JSONArray(text)
            buildList {
                for (index in 0 until records.length().coerceAtMost(100)) {
                    val item = records.optJSONObject(index) ?: continue
                    val url = item.optString("url")
                    if (!BrowserUrlPolicy.isNetworkUrl(url)) continue
                    add(Entry(
                        url = url,
                        title = item.optString("title").ifBlank { url },
                        visitedAt = item.optLong("at", 0L)
                    ))
                }
            }
        } catch (_: Exception) {
            // Do not mutate an unexpectedly malformed history store.
            emptyList()
        }
    }

    fun record(url: String, title: String) {
        if (!BrowserUrlPolicy.isNetworkUrl(url)) return
        val history = list().toMutableList()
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
    }
}
