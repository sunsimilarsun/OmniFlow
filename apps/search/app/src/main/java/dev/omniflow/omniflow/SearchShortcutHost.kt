package dev.omniflow.omniflow

import android.app.Activity

internal object SearchShortcutHost {
    /** Check alongside the caller's resumed-session generation on the main thread.
     * Focus and windowVisibility can still belong to the closing confirmation dialog.
     */
    fun isVisible(activity: Activity): Boolean {
        val decor = activity.window.decorView
        return !activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow &&
            decor.isShown && decor.windowToken != null
    }
}
