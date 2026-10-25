package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context

/** Separate from Router rules, Browser history and Media3 downloads. */
internal class HomeLayoutStore(context: Context) {
    private val prefs = context.getSharedPreferences("omniflow_home_v1", Context.MODE_PRIVATE)
    var pageCount: Int
        get() = (prefs.getInt("pages", 2)).coerceIn(1, 5)
        set(value) { prefs.edit().putInt("pages", value.coerceIn(1, 5)).apply() }
    var columns: Int
        get() = (prefs.getInt("columns", 4)).coerceIn(3, 6)
        set(value) { prefs.edit().putInt("columns", value.coerceIn(3, 6)).apply() }
    var currentPage: Int
        get() = prefs.getInt("current_page", 0).coerceIn(0, pageCount - 1)
        set(value) { prefs.edit().putInt("current_page", value.coerceIn(0, pageCount - 1)).apply() }

    private fun key(page: Int) = "pins_$page"
    fun pins(page: Int): List<String> {
        if (page !in 0 until pageCount) return emptyList()
        return prefs.getString(key(page), "").orEmpty()
            .split('\n').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != null }
            .distinct().take(30)
    }
    private fun save(page: Int, pins: List<String>) {
        prefs.edit().putString(key(page), pins.distinct().take(30).joinToString("\n")).apply()
    }
    fun pin(page: Int, component: ComponentName): Boolean {
        if (page !in 0 until pageCount) return false
        val current = pins(page)
        val id = component.flattenToString()
        if (current.contains(id) || current.size >= 30) return false
        save(page, current + id)
        return true
    }
    fun unpin(page: Int, component: ComponentName) {
        if (page !in 0 until pageCount) return
        save(page, pins(page).filterNot { it == component.flattenToString() })
    }
    fun addPage(): Boolean {
        if (pageCount >= 5) return false
        pageCount += 1
        currentPage = pageCount - 1
        return true
    }
    fun removeLastPage(): Boolean {
        if (pageCount <= 1) return false
        val removed = pageCount - 1
        if (pins(removed).isNotEmpty()) return false // no silent data loss
        prefs.edit().remove(key(removed)).putInt("pages", removed)
            .putInt("current_page", currentPage.coerceAtMost(removed - 1)).apply()
        return true
    }
}
