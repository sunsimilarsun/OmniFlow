package dev.omniflow.omniflow

import android.content.Context
import java.net.URI

/** Browser-owned preferences. Validation completes before any persisted value changes. */
internal class BrowserPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Values(
        val defaultEngine: String = "bing",
        val homepageUrl: String = BrowserUrlPolicy.BLANK,
        val restoreSession: Boolean = true,
        val showRecent: Boolean = true,
        val recordHistory: Boolean = true,
        val theme: String = "system",
        val mediaAutoVerify: Boolean = true,
    )

    val defaultEngine: String get() = string("defaultEngine", "bing")
        .takeIf { id -> BrowserSearchPolicy.engines.any { it.id == id } } ?: "bing"
    val homepageUrl: String get() = normalizeHomepage(string("homepageUrl", BrowserUrlPolicy.BLANK))
        ?: BrowserUrlPolicy.BLANK
    val restoreSession: Boolean get() = boolean("restoreSession", true)
    val showRecent: Boolean get() = boolean("showRecent", true)
    val recordHistory: Boolean get() = boolean("recordHistory", true)
    val theme: String get() = string("theme", "system").takeIf { it in THEMES } ?: "system"
    val mediaAutoVerify: Boolean get() = boolean("mediaAutoVerify", true)

    fun read() = Values(defaultEngine, homepageUrl, restoreSession, showRecent, recordHistory, theme, mediaAutoVerify)

    fun save(value: Values) {
        require(BrowserSearchPolicy.engines.any { it.id == value.defaultEngine }) { "Invalid search engine" }
        require(value.theme in THEMES) { "Invalid theme" }
        val homepage = requireNotNull(normalizeHomepage(value.homepageUrl)) { "Invalid homepage URL" }
        prefs.edit().putString("defaultEngine", value.defaultEngine).putString("homepageUrl", homepage)
            .putBoolean("restoreSession", value.restoreSession).putBoolean("showRecent", value.showRecent)
            .putBoolean("recordHistory", value.recordHistory).putString("theme", value.theme)
            .putBoolean("mediaAutoVerify", value.mediaAutoVerify).apply()
    }

    /** Resets only these preferences, never bookmarks, cookies, subscriptions or scripts. */
    fun reset() = save(Values())

    private fun string(key: String, fallback: String): String =
        try { prefs.getString(key, fallback) ?: fallback } catch (_: ClassCastException) { fallback }

    private fun boolean(key: String, fallback: Boolean): Boolean =
        try { prefs.getBoolean(key, fallback) } catch (_: ClassCastException) { fallback }

    companion object {
        const val PREFS = "omniflow_browser_preferences_v1"
        val THEMES = listOf("system", "light", "dark")

        fun normalizeHomepage(raw: String): String? {
            val normalized = BrowserUrlPolicy.normalize(raw) ?: return null
            if (normalized == BrowserUrlPolicy.BLANK) return normalized
            return try {
                val uri = URI(normalized)
                normalized.takeIf {
                    uri.scheme.lowercase() in setOf("http", "https") &&
                        !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535
                }
            } catch (_: Exception) { null }
        }
    }
}
