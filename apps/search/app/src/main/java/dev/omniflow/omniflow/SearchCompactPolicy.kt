package dev.omniflow.omniflow

import kotlin.math.abs

/** Presentation decisions only: no storage, discovery or authorization side effects. */
internal object SearchCompactPolicy {
    const val SEARCH = "search"
    const val SHORTCUTS = "shortcuts"
    val groups = listOf(SEARCH to "搜索", SHORTCUTS to "快捷方式")
    enum class LeftAction { LOADING, UNAVAILABLE, CHOOSE, SEARCH }
    fun leftAction(loading: Boolean, ready: Boolean, text: String, validDefault: Boolean): LeftAction = when {
        loading -> LeftAction.LOADING
        !ready -> LeftAction.UNAVAILABLE
        text.isBlank() || !validDefault -> LeftAction.CHOOSE
        else -> LeftAction.SEARCH
    }
    fun canChoose(enabled: Boolean, acceptsQuery: Boolean) = enabled && acceptsQuery
    fun group(kind: String, staticReference: Boolean = false): String? = when {
        staticReference -> SHORTCUTS
        kind == "WEB" || kind == "APP_SEARCH" -> SEARCH
        kind == "APP_FUNCTION" || kind == "APP_LAUNCH" -> SHORTCUTS
        else -> null
    }
    fun nextIndex(index: Int, delta: Int, size: Int): Int =
        if (size <= 0) 0 else (index + delta.coerceIn(-1, 1)).coerceIn(0, size - 1)
    fun validCategory(group: String, category: Int): Int = when (group) {
        SEARCH -> category.takeIf { it in 1..2 } ?: 0
        SHORTCUTS -> category.takeIf { it in 3..4 } ?: 0
        else -> 0
    }
    data class Page(var category: Int = 0, var origin: String = "all",
                    var page: Int = 0, var scroll: Int = 0)
}

/** A single horizontal gesture; vertical/edge/long-press/multitouch paths never switch. */
internal class SearchSwipePolicy(private val slop: Float, private val distance: Float,
                                 private val longPressMs: Long) {
    enum class Axis { PENDING, HORIZONTAL, VERTICAL, CANCELLED }
    var axis = Axis.CANCELLED
        private set
    private var x = 0f
    private var y = 0f
    private var at = 0L
    fun start(x: Float, y: Float, time: Long, edge: Boolean) {
        this.x = x; this.y = y; at = time
        axis = if (edge) Axis.CANCELLED else Axis.PENDING
    }
    fun cancel() { axis = Axis.CANCELLED }
    fun move(x: Float, y: Float, time: Long, pointers: Int): Boolean {
        if (pointers != 1) cancel()
        if (axis == Axis.PENDING) {
            val dx = abs(x - this.x); val dy = abs(y - this.y)
            when {
                time - at >= longPressMs -> cancel()
                dy > slop && dy >= dx -> axis = Axis.VERTICAL
                dx > slop && dx > dy * 1.4f -> axis = Axis.HORIZONTAL
            }
        }
        return axis == Axis.HORIZONTAL
    }
    fun finish(x: Float, y: Float, time: Long, pointers: Int): Int {
        move(x, y, time, pointers)
        val dx = x - this.x; val dy = y - this.y
        val delta = if (axis == Axis.HORIZONTAL && abs(dx) >= maxOf(distance, 3 * slop) &&
            abs(dx) > abs(dy) * 1.4f) { if (dx < 0) 1 else -1 } else 0
        cancel()
        return delta
    }
}
