package dev.omniflow.rss

import android.content.SharedPreferences

/** Keys include the fixed subscription code, not the row number, title or publication date. */
class ReadingStore(private val preferences: SharedPreferences) {
    fun flags(item: Article) = Flags(
        read = preferences.getBoolean("read/${item.key}", false),
        saved = preferences.getBoolean("saved/${item.key}", false),
    )

    fun markRead(item: Article, read: Boolean) = set("read/${item.key}", read)

    fun favorite(item: Article, saved: Boolean) = set("saved/${item.key}", saved)

    private fun set(key: String, enabled: Boolean) {
        val edit = preferences.edit()
        if (enabled) edit.putBoolean(key, true) else edit.remove(key)
        edit.apply()
    }

    companion object {
        const val FILE = "reading-v1"
    }
}
