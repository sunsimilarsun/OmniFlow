package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.appwidget.AppWidgetHostView

/** Only the body is a gesture host: header, fixed dots and Dock are outside. */
internal class HomeGestureLayout(context: Context, private val run: (HomeGesture) -> Unit) : LinearLayout(context) {
    var contentScroll: ScrollView? = null
    var searchZone: View? = null
    private val policy = HomeGesturePolicy(OmniNativeUi.dp(context, 56).toFloat())
    private var tracking = false
    private var claimed = false
    private var childOwns = false
    private var downTime = 0L
    private var pointerId = -1
    init { orientation = VERTICAL }
    private fun contains(v: View?, x: Float, y: Float): Boolean {
        if (v == null || v.visibility != VISIBLE) return false
        val r = Rect(); return v.getGlobalVisibleRect(r) && r.contains(x.toInt(), y.toInt())
    }
    private fun hit(v: View, x: Float, y: Float): HomeTouchRegion? {
        if (!contains(v, x, y)) return null
        if (v is AppWidgetHostView) return HomeTouchRegion.WIDGET
        if (v !== this && v !== searchZone && (v.isClickable || v.isLongClickable)) return HomeTouchRegion.INTERACTIVE
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) {
            val found = hit(v.getChildAt(i), x, y); if (found != null) return found
        }
        return null
    }
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept && !claimed) { childOwns = true; policy.cancel() }
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            claimed = false; childOwns = false; pointerId = event.getPointerId(0); downTime = event.eventTime
            val loc = IntArray(2); getLocationOnScreen(loc)
            val x = event.rawX - loc[0]; val y = event.rawY - loc[1]
            val edge = OmniNativeUi.dp(context, 18)
            val system = if (Build.VERSION.SDK_INT >= 29) rootWindowInsets?.systemGestureInsets else null
            val left = maxOf(edge, system?.left ?: 0); val right = maxOf(edge, system?.right ?: 0)
            val region = when {
                event.rawX <= left || event.rawX >= resources.displayMetrics.widthPixels - right -> HomeTouchRegion.SYSTEM_EDGE
                contains(searchZone, event.rawX, event.rawY) -> HomeTouchRegion.SEARCH_ZONE
                else -> hit(this, event.rawX, event.rawY) ?: HomeTouchRegion.BLANK_CONTENT
            }
            tracking = region == HomeTouchRegion.BLANK_CONTENT || region == HomeTouchRegion.SEARCH_ZONE
            val scroll = contentScroll
            policy.down(x, y, width.toFloat(), region,
                scroll != null && (scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)))
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.eventTime - downTime > 1600L) {
            policy.cancel(); childOwns = true
        }
        if (!childOwns && event.pointerCount == 1 && event.getPointerId(0) == pointerId &&
            event.actionMasked in listOf(MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val loc = IntArray(2); getLocationOnScreen(loc)
            val decision = policy.move(event.rawX - loc[0], event.rawY - loc[1])
            if (decision != HomeGesture.NONE && !claimed) {
                val cancel = MotionEvent.obtain(event); cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel); cancel.recycle(); claimed = true
            }
        }
        if (claimed) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val loc = IntArray(2); getLocationOnScreen(loc)
                val result = if (childOwns) HomeGesture.NONE else policy.up(event.rawX - loc[0], event.rawY - loc[1])
                claimed = false; tracking = false; pointerId = -1
                if (result != HomeGesture.NONE) run(result)
            } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) { claimed = false; tracking = false; pointerId = -1 }
            return true
        }
        val handled = super.dispatchTouchEvent(event)
        // A blank, non-clickable search zone must own DOWN to receive its MOVE/UP.
        // This does not consume system edges, interactive children or Widgets.
        val consumesSequence = tracking
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            tracking = false; pointerId = -1
        }
        return handled || consumesSequence
    }
}
