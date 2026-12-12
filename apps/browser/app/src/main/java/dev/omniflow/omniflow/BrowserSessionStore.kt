package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Collections
import java.util.Locale

/**
 * Browser-owned cold-start session. Only bounded tab URLs/titles and the selected
 * index are persisted: never a WebView Bundle, form data, cookies or page state.
 * A bad record remains available for explicit recovery instead of being replaced
 * by a new blank session. The foreground marker is independent of page updates.
 */
internal class BrowserSessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    data class Tab(val url: String, val title: String)
    data class Snapshot(val tabs: List<Tab>, val activeIndex: Int, val wasActive: Boolean)

    @Volatile var loadError: String? = null
        private set
    private var cachedRaw: String? = null
    private var cachedMarker = false
    private var cachedSnapshot: Snapshot? = null
    private var cacheValid = false

    /** Null with no loadError means that there is no saved session. */
    @Synchronized fun load(): Snapshot? {
        return try {
            val raw = prefs.getString(SESSION, null)
            val marker = prefs.getBoolean(ACTIVE, false)
            if (cacheValid && raw == cachedRaw && marker == cachedMarker) {
                loadError = null
                cachedSnapshot
            } else {
                val result = raw?.let { decode(it, marker) }
                remember(raw, marker, result)
                loadError = null
                result
            }
        } catch (_: Exception) {
            loadError = "上次会话暂不可读；原记录保留，请明确清除后再保存"
            null
        }
    }

    /** Empty sessions must be removed with clear(), not encoded as a new start. */
    @Synchronized fun save(tabs: List<Tab>, activeIndex: Int) {
        val previous = load()
        check(loadError == null) { loadError!! }
        require(tabs.size in 1..MAX_TABS) { "会话最多保存 8 个标签，空会话请明确清除" }
        require(activeIndex in tabs.indices) { "当前标签位置无效；上次会话未修改" }
        val normalized = tabs.map { tab ->
            require(validUrl(tab.url)) { "标签网址无效或过长；上次会话未修改" }
            tab.copy(title = tab.title.take(MAX_TITLE_LENGTH))
        }
        val array = JSONArray()
        normalized.forEach { tab -> array.put(JSONObject().put("url", tab.url).put("title", tab.title)) }
        val raw = JSONObject().put("version", VERSION).put("tabs", array)
            .put("activeIndex", activeIndex).toString()
        require(raw.length <= MAX_JSON_CHARS) { "会话记录超过存储上限；上次会话未修改" }
        if (raw != cachedRaw) prefs.edit().putString(SESSION, raw).apply()
        // load() already verified the marker type, including when no tabs exist.
        val marker = previous?.wasActive ?: cachedMarker
        remember(raw, marker, Snapshot(immutable(normalized), activeIndex, marker))
    }

    /**
     * Mark true after the old session has been inspected. Mark false only when a
     * foreground session leaves normally. save()/load() never reset this marker.
     */
    @Synchronized fun markActive(active: Boolean) {
        val previous = load()
        check(loadError == null) { loadError!! }
        if (active != cachedMarker) prefs.edit().putBoolean(ACTIVE, active).apply()
        remember(cachedRaw, active, previous?.copy(wasActive = active))
    }

    /** Explicit discard also permits recovery from malformed or future data. */
    @Synchronized fun clear() {
        prefs.edit().remove(SESSION).remove(ACTIVE).apply()
        remember(null, false, null)
        loadError = null
    }

    private fun decode(raw: String, marker: Boolean): Snapshot {
        require(raw.length <= MAX_JSON_CHARS)
        val root = JSONObject(raw)
        require(root.get("version") == VERSION)
        val items = root.getJSONArray("tabs")
        require(items.length() in 1..MAX_TABS)
        val active = root.get("activeIndex")
        require(active is Int && active in 0 until items.length())
        val tabs = (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            val url = item.get("url")
            val title = item.get("title")
            require(url is String && validUrl(url))
            require(title is String && title.length <= MAX_TITLE_LENGTH)
            Tab(url, title)
        }
        return Snapshot(immutable(tabs), active, marker)
    }

    private fun remember(raw: String?, marker: Boolean, snapshot: Snapshot?) {
        cachedRaw = raw
        cachedMarker = marker
        cachedSnapshot = snapshot
        cacheValid = true
    }

    private fun immutable(tabs: List<Tab>): List<Tab> = Collections.unmodifiableList(ArrayList(tabs))

    companion object {
        internal const val PREFERENCES = "omniflow_browser_session_v1"
        internal const val SESSION = "session"
        internal const val ACTIVE = "active"
        const val MAX_TABS = 8
        const val MAX_TITLE_LENGTH = 300
        const val MAX_JSON_CHARS = 256 * 1024
        private const val VERSION = 1

        private fun validUrl(url: String): Boolean {
            if (url == BrowserUrlPolicy.BLANK) return true
            if (url.length > BrowserUrlPolicy.MAX_URL_LENGTH || url.any { it.isWhitespace() || it.isISOControl() }) return false
            return try {
                val uri = URI(url)
                uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
                    !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535
            } catch (_: Exception) { false }
        }
    }
}
