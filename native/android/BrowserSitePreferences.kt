package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray

/**
 * Per-host opt-out for offline blocking and cosmetic filtering.
 *
 * Browser-only preferences; instantiated after an explicit browser launch.
 * An immutable volatile snapshot lets shouldInterceptRequest avoid disk IO and
 * mutating collections on the WebView's IO threads.
 */
internal class BrowserSitePreferences(context: Context) {
    private val prefs = context.getSharedPreferences(
        "omniflow_browser_site_settings_b2", Context.MODE_PRIVATE
    )

    @Volatile private var disabledHosts: Set<String> = load()

    private fun load(): Set<String> {
        return try {
            val array = JSONArray(prefs.getString("disabled_hosts", "[]"))
            buildSet {
                for (index in 0 until array.length().coerceAtMost(200)) {
                    val host = array.optString(index)
                    if (host.isNotBlank() && host.length <= 253 &&
                        !host.contains('/') && !host.contains(':')) add(host)
                }
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun filteringEnabled(pageUrl: String?): Boolean {
        val host = BrowserAdBlockPolicy.hostOf(pageUrl) ?: return false
        return !disabledHosts.contains(host)
    }

    /** Only called from BrowserActivity's main thread. */
    fun setFilteringEnabled(pageUrl: String?, enabled: Boolean): Boolean {
        val host = BrowserAdBlockPolicy.hostOf(pageUrl) ?: return false
        val next = disabledHosts.toMutableSet()
        if (enabled) {
            next.remove(host)
        } else {
            if (next.size >= 200 && host !in next) return false
            next.add(host)
        }
        disabledHosts = next.toSet()
        val array = JSONArray()
        for (item in next.sorted()) array.put(item)
        prefs.edit().putString("disabled_hosts", array.toString()).apply()
        return true
    }
}


/**
 * B08 private persistence. All mutations occur on BrowserActivity's UI thread.
 * A corrupt payload blocks writes rather than silently clearing user scripts.
 * The size and count caps keep synchronous SharedPreferences commits bounded.
 */
internal class BrowserUserScriptStore(context: Context) {
    private val prefs = context.getSharedPreferences(
        "omniflow_browser_user_scripts_b08", Context.MODE_PRIVATE
    )
    private data class State(
        val entries: List<BrowserUserScriptRules.Entry>,
        val disabledHosts: Set<String>
    )
    private var state = State(emptyList(), emptySet())
    var loadError: String? = null
        private set
    var revision: Long = 0L
        private set

    init {
        val saved = try { prefs.getString("state_v1", null) }
            catch (_: ClassCastException) {
                loadError = "脚本配置类型异常；已禁止写入以保护原始数据"
                null
            }
        if (saved != null) {
            try {
                val root = org.json.JSONObject(saved)
                if (root.getInt("schema") != 1) error("schema")
                val scripts = root.getJSONArray("scripts")
                if (scripts.length() > BrowserUserScriptRules.MAX_SCRIPTS) error("count")
                val loaded = mutableListOf<BrowserUserScriptRules.Entry>()
                val ids = mutableSetOf<String>()
                for (index in 0 until scripts.length()) {
                    val item = scripts.getJSONObject(index)
                    fun strings(key: String): List<String> {
                        val array = item.getJSONArray(key)
                        if (array.length() > 20) error("pattern count")
                        return (0 until array.length()).map { array.getString(it) }
                    }
                    val entry = BrowserUserScriptRules.Entry(
                        id = item.getString("id"),
                        name = item.getString("name"),
                        version = item.getString("version"),
                        matches = strings("matches"),
                        excludes = strings("excludes"),
                        runAt = item.getString("runAt"),
                        source = item.getString("source"),
                        enabled = item.getBoolean("enabled")
                    )
                    if (entry.id.isBlank() || !ids.add(entry.id) ||
                        BrowserUserScriptRules.validate(entry) != null) error("invalid entry")
                    loaded.add(entry)
                }
                val hostsArray = root.getJSONArray("disabledHosts")
                if (hostsArray.length() > 200) error("host count")
                val hosts = (0 until hostsArray.length()).map { hostsArray.getString(it) }
                if (hosts.any { it.length > 253 || it.isBlank() ||
                    it.contains('/') || it.contains(':') || it != it.lowercase(java.util.Locale.ROOT) })
                    error("invalid host")
                if (loaded.sumOf { it.source.toByteArray(Charsets.UTF_8).size } >
                    BrowserUserScriptRules.MAX_TOTAL_BYTES) error("total bytes")
                state = State(loaded, hosts.toSet())
            } catch (_: Exception) {
                loadError = "脚本配置无法读取；已禁止写入以保护原始数据"
            }
        }
    }

    fun entries(): List<BrowserUserScriptRules.Entry> = state.entries.toList()
    fun disabledHosts(): Set<String> = state.disabledHosts.toSet()
    fun siteEnabled(url: String?): Boolean {
        val host = BrowserUserScriptRules.hostOf(url) ?: return false
        return host !in state.disabledHosts
    }

    private fun save(next: State): String? {
        if (loadError != null) return loadError
        if (next.entries.size > BrowserUserScriptRules.MAX_SCRIPTS) return "最多保存 30 个脚本"
        if (next.entries.sumOf { it.source.toByteArray(Charsets.UTF_8).size } >
            BrowserUserScriptRules.MAX_TOTAL_BYTES) return "脚本总大小不得超过 256 KiB"
        val root = org.json.JSONObject().put("schema", 1)
        val scripts = org.json.JSONArray()
        for (entry in next.entries) {
            scripts.put(org.json.JSONObject()
                .put("id", entry.id).put("name", entry.name)
                .put("version", entry.version)
                .put("matches", org.json.JSONArray(entry.matches))
                .put("excludes", org.json.JSONArray(entry.excludes))
                .put("runAt", entry.runAt).put("source", entry.source)
                .put("enabled", entry.enabled))
        }
        root.put("scripts", scripts)
        root.put("disabledHosts", org.json.JSONArray(next.disabledHosts.sorted()))
        if (!prefs.edit().putString("state_v1", root.toString()).commit())
            return "脚本保存失败：设备存储未写入"
        state = next
        revision++
        return null
    }

    fun upsert(item: BrowserUserScriptRules.Entry): String? {
        val id = item.id.ifBlank { java.util.UUID.randomUUID().toString() }
        val entry = item.copy(id = id)
        BrowserUserScriptRules.validate(entry)?.let { return it }
        BrowserUserScriptRules.compatibilityIssues(entry.source).firstOrNull()?.let { return "脚本不兼容：" + it }
        val index = state.entries.indexOfFirst { it.id == id }
        val next = state.entries.toMutableList()
        if (index >= 0) next[index] = entry else next.add(entry)
        return save(state.copy(entries = next))
    }

    fun setEnabled(id: String, enabled: Boolean): String? {
        val index = state.entries.indexOfFirst { it.id == id }
        if (index < 0) return "脚本已不存在"
        val next = state.entries.toMutableList()
        next[index] = next[index].copy(enabled = enabled)
        return save(state.copy(entries = next))
    }

    fun delete(id: String): String? {
        if (state.entries.none { it.id == id }) return "脚本已不存在"
        return save(state.copy(entries = state.entries.filterNot { it.id == id }))
    }

    fun setSiteEnabled(url: String?, enabled: Boolean): String? {
        val host = BrowserUserScriptRules.hostOf(url) ?: return "只支持 HTTP/HTTPS 网站"
        val hosts = state.disabledHosts.toMutableSet()
        if (enabled) hosts.remove(host)
        else {
            if (host !in hosts && hosts.size >= 200) return "最多关闭 200 个网站"
            hosts.add(host)
        }
        return save(state.copy(disabledHosts = hosts))
    }
}
