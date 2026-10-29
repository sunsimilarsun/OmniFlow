package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.view.View

/**
 * One stable Core-owned native UI surface for optional ZIP modules.
 * The platform owns ModuleHostActivity; module code only provides a screen
 * delegate. Unlike an unattached Activity, this has a real Context/window.
 */
abstract class HostedModuleScreen(val host: ModuleHostActivity) : ContextWrapper(host) {
    val window get() = host.window
    val intent get() = host.intent
    val isFinishing get() = host.isFinishing
    val isDestroyed get() = host.isDestroyed
    fun setIntent(value: Intent) = host.setIntent(value)
    fun setContentView(value: View) = host.setContentView(value)
    fun finish() = host.finish()
    fun runOnUiThread(action: Runnable) = host.runOnUiThread(action)
    fun startActivityForResult(intent: Intent, requestCode: Int) =
        host.startActivityForResult(intent, requestCode)
    fun setTaskDescription(value: ActivityManager.TaskDescription) =
        host.setTaskDescription(value)
    open fun onCreate(state: Bundle?) {}
    open fun onResume() {}
    open fun onPause() {}
    open fun onDestroy() {}
    open fun onNewIntent(intent: Intent) {}
    open fun onSaveInstanceState(state: Bundle) {}
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    open fun onBackPressed() = host.finish()
    open fun dispatchTouchEvent(event: MotionEvent): Boolean = host.dispatchHostTouch(event)

    companion object { const val RESULT_OK = Activity.RESULT_OK }
}

/** Optional short job. The module must persist its own work before ACK. */
interface HostedModuleJob {
    fun run(context: Context, opaqueToken: String)
}

/**
 * Every generic module uses this same binary interface in a distinct verified
 * ZIP ClassLoader. It cannot add AndroidManifest components or new Dart AOT.
 */
interface ZipSignedModuleEntrypointV1 : ZipProbeEntrypoint {
    val moduleId: String
}

/**
 * Special Android component host readiness hook. Core never trusts a simple
 * manifest selfTest as proof that Android services, themes, dependencies and
 * resources can actually be instantiated. A candidate must opt in explicitly
 * after the module's implementation can validate those requirements.
 */
interface ZipSystemHostedModuleEntrypointV1 : ZipSignedModuleEntrypointV1 {
    fun hostReady(context: Context): Boolean
}

interface ZipHostedModuleEntrypointV1 : ZipSignedModuleEntrypointV1 {
    fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen
    fun createJob(action: String): HostedModuleJob?
}
