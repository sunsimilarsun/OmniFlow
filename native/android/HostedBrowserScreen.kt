package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.view.View

/** Core ABI v1. The real Activity stays in Core; all browser behavior stays in the module. */
abstract class HostedBrowserScreen(val host: BrowserHostActivity) : ContextWrapper(host) {
    val window get() = host.window
    val intent get() = host.intent
    val isFinishing get() = host.isFinishing
    val isDestroyed get() = host.isDestroyed
    fun setIntent(value: Intent) = host.setIntent(value)
    fun setContentView(view: View) = host.setContentView(view)
    fun finish() = host.finish()
    fun runOnUiThread(action: Runnable) = host.runOnUiThread(action)
    fun setTaskDescription(value: ActivityManager.TaskDescription) = host.setTaskDescription(value)
    fun startActivityForResult(intent: Intent, code: Int) = host.startActivityForResult(intent, code)
    open fun onCreate(state: Bundle?) {}
    open fun onNewIntent(intent: Intent) {}
    open fun onSaveInstanceState(state: Bundle) {}
    open fun onResume() {}
    open fun onPause() {}
    open fun onDestroy() {}
    open fun onBackPressed() = host.finish()
    open fun dispatchTouchEvent(event: MotionEvent): Boolean = host.dispatchHostTouch(event)
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    companion object { const val RESULT_OK = Activity.RESULT_OK }
}

interface ZipBrowserEntrypoint : ZipProbeEntrypoint {
    fun create(host: BrowserHostActivity): HostedBrowserScreen
}
