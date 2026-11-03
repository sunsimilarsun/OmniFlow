package dev.omniflow.omniflow

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout

/** Wrap ONLY the result/list viewport. Inputs, tab scrolling and Dock stay outside. */
internal class SearchSwipeHost(context: Context, private val onStep: (Int) -> Unit) : FrameLayout(context) {
    private val policy = SearchSwipePolicy(ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        OmniNativeUi.dp(context, 48).toFloat(), ViewConfiguration.getLongPressTimeout().toLong())
    private val rootPosition = IntArray(2)
    private var ownsGesture = false
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ownsGesture = false
                val fallback = OmniNativeUi.dp(context, 24)
                rootView.getLocationOnScreen(rootPosition)
                val rootX = event.rawX - rootPosition[0]
                val rightDistance = rootView.width - rootX
                val edge = rootX <= fallback || rightDistance <= fallback ||
                    (Build.VERSION.SDK_INT >= 29 && rootWindowInsets?.systemGestureInsets?.let {
                        rootX <= it.left || rightDistance <= it.right
                    } == true)
                policy.start(event.x, event.y, event.eventTime, edge)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> policy.cancel()
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            ownsGesture = false; policy.cancel()
        }
        return handled
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE &&
            policy.move(event.x, event.y, event.eventTime, event.pointerCount)) {
            ownsGesture = true
            parent?.requestDisallowInterceptTouchEvent(true)
            return true // ViewGroup delivers ACTION_CANCEL to the old child target.
        }
        return false
    }
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept && !ownsGesture) policy.cancel()
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> ownsGesture = policy.move(event.x, event.y, event.eventTime, event.pointerCount)
            MotionEvent.ACTION_UP -> {
                val step = policy.finish(event.x, event.y, event.eventTime, event.pointerCount)
                if (step != 0) onStep(step)
                else if (!ownsGesture) performClick()
            }
            MotionEvent.ACTION_CANCEL -> policy.cancel()
        }
        return true
    }
    override fun performClick(): Boolean = super.performClick()
    override fun onDetachedFromWindow() { policy.cancel(); super.onDetachedFromWindow() }
}
