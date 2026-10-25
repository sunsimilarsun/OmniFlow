package dev.omniflow.omniflow

import android.content.Context

internal object HomeSnapshotStore {
    private const val NAME = "omniflow_home_summary_v1"
    data class Data(val rss: String, val gmail: Int, val outlook: Int, val lastUpdate: Long)
    fun read(context: Context): Data {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return Data(p.getString("rss", "").orEmpty().take(200),
            p.getInt("Gmail", -1), p.getInt("Outlook", -1),
            p.getLong("lastUpdate", 0L))
    }
    fun updateRss(context: Context, headlines: List<String>, whenMs: Long) {
        val safe = headlines.take(2).map { it.trim().take(90) }.joinToString("\n")
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("rss", safe).putLong("lastUpdate", whenMs).apply()
    }
    fun updateUnread(context: Context, provider: String, count: Int, whenMs: Long) {
        if (provider != "Gmail" && provider != "Outlook") return
        val editor = context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt(provider, count.coerceIn(-1, 99999))
        // Disconnecting a mailbox must not erase an unrelated RSS sync time.
        if (whenMs > 0L) editor.putLong("lastUpdate", whenMs)
        editor.apply()
    }
}
