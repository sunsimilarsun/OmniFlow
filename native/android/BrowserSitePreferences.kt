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
