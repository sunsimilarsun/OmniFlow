package dev.omniflow.omniflow

import android.content.Context

internal object HomeSnapshotStore {
    private const val NAME = "omniflow_home_summary_v1"
    data class Data(val rss: String, val lastUpdate: Long)

    fun read(context: Context): Data {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return Data(p.getString("rss", "").orEmpty().take(200),
            p.getLong("lastUpdate", 0L))
    }

    fun updateRss(context: Context, headlines: List<String>, whenMs: Long) {
        val safe = headlines.take(2).map { it.trim().take(90) }.joinToString("\n")
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("rss", safe).putLong("lastUpdate", whenMs).apply()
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
