package dev.omniflow.omniflow

import kotlin.math.abs

internal enum class HomeGesture { NONE, PREVIOUS, NEXT, SEARCH }
internal enum class HomeTouchRegion { BLANK_CONTENT, SEARCH_ZONE, INTERACTIVE, WIDGET, SYSTEM_EDGE }

/** No timers to suppress unrelated future clicks; ownership lasts for one pointer stream. */
internal class HomeGesturePolicy(private val threshold: Float = 56f) {
    private var region = HomeTouchRegion.SYSTEM_EDGE
    private var startX = 0f
    private var startY = 0f
    private var center = false
    private var scrollable = false
    private var cancelled = true
    private var owner = HomeGesture.NONE
    init { require(threshold.isFinite() && threshold > 0) }
    fun down(x: Float, y: Float, width: Float, hit: HomeTouchRegion, canScroll: Boolean) {
        startX = x; startY = y; region = hit; scrollable = canScroll
        center = width > 0 && x > width * .12f && x < width * .88f
        cancelled = !x.isFinite() || !y.isFinite() || !width.isFinite() || width <= 0
        owner = HomeGesture.NONE
    }
    fun cancel() { cancelled = true; owner = HomeGesture.NONE }
    fun move(x: Float, y: Float): HomeGesture {
        if (cancelled || !x.isFinite() || !y.isFinite()) { cancel(); return HomeGesture.NONE }
        if (owner != HomeGesture.NONE) return owner
        if (region !in setOf(HomeTouchRegion.BLANK_CONTENT, HomeTouchRegion.SEARCH_ZONE)) return HomeGesture.NONE
        val dx = x - startX; val dy = y - startY
        owner = when {
            abs(dx) >= threshold && abs(dx) > abs(dy) * 1.45f ->
                if (dx > 0) HomeGesture.PREVIOUS else HomeGesture.NEXT
            -dy >= threshold && -dy > abs(dx) * 1.4f && center &&
                (region == HomeTouchRegion.SEARCH_ZONE || !scrollable) -> HomeGesture.SEARCH
            else -> HomeGesture.NONE
        }
        return owner
    }
    fun up(x: Float, y: Float): HomeGesture {
        val result = move(x, y)
        val dx = x - startX; val dy = y - startY
        val valid = when (result) {
            HomeGesture.PREVIOUS -> dx >= threshold && dx > abs(dy) * 1.45f
            HomeGesture.NEXT -> -dx >= threshold && -dx > abs(dy) * 1.45f
            HomeGesture.SEARCH -> -dy >= threshold && -dy > abs(dx) * 1.4f
            else -> false
        }
        cancel()
        return if (valid) result else HomeGesture.NONE
    }
}
