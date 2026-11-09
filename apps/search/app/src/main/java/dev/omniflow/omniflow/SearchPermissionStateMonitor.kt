package dev.omniflow.omniflow

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** Foreground-only observation. Events are hints to reread Android, never proof of a grant. */
internal class SearchPermissionStateMonitor(
    context: Context,
    private val changed: (Snapshot) -> Unit,
    private val read: () -> Snapshot = { inspect(context.applicationContext) }
) {
    data class Snapshot(val assistant: SearchAssistantAccess.State, val contacts: Boolean, val calendar: Boolean,
                        val error: String? = null)
    private val app = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private val reader = SearchLoadCoordinator("search-permission-status")
    private var active = false
    private var generation = 0L
    private var receiverRegistered = false
    private var observerRegistered = false
    private var previous: Snapshot? = null
    private val observer = object : ContentObserver(ui) { override fun onChange(selfChange: Boolean) = refresh() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refresh() }
    }

    fun start() {
        if (active) return
        active = true
        receiverRegistered = runCatching {
            val filter = IntentFilter(action(app))
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") app.registerReceiver(receiver, filter)
            true
        }.getOrDefault(false)
        observerRegistered = runCatching {
            app.contentResolver.registerContentObserver(Settings.Secure.getUriFor("assistant"), false, observer)
            app.contentResolver.registerContentObserver(Settings.Secure.getUriFor("voice_interaction_service"), false, observer)
            true
        }.getOrElse { runCatching { app.contentResolver.unregisterContentObserver(observer) }; false }
        refresh()
    }

    fun refresh() {
        if (!active) return
        val token = ++generation
        ui.removeCallbacksAndMessages(null)
        // Role assignment and service readiness are separate asynchronous platform events.
        // Retry past the old single 700 ms check, while observers handle later changes.
        for (delay in longArrayOf(0, 250, 800, 1800, 3500)) ui.postDelayed({
            if (!active || generation != token) return@postDelayed
            reader.submit { current ->
                val result = runCatching(read)
                ui.post {
                    if (!active || generation != token || !current()) return@post
                    result.onSuccess { latest ->
                        if (latest != previous) NativeShortcutSearch.invalidate()
                        previous = latest
                        changed(latest)
                    }.onFailure {
                        changed(Snapshot(SearchAssistantAccess.State(false, false, "query_failed", true,
                            voiceQueryFailed = true),
                            false, false, "权限状态检查失败，请刷新重试。"))
                    }
                }
            }
        }, delay)
    }

    fun stop() {
        active = false; generation++; ui.removeCallbacksAndMessages(null); reader.cancel()
        if (receiverRegistered) runCatching { app.unregisterReceiver(receiver) }
        if (observerRegistered) runCatching { app.contentResolver.unregisterContentObserver(observer) }
        receiverRegistered = false; observerRegistered = false
    }
    fun close() { stop(); reader.close() }

    companion object {
        private fun action(context: Context) = context.packageName + ".ASSISTANT_STATE_CHANGED"
        fun announceAssistantChange(context: Context) {
            NativeShortcutSearch.invalidate()
            // The voice service runs in :assistant, so an in-memory invalidation alone is insufficient.
            context.sendBroadcast(Intent(action(context)).setPackage(context.packageName))
        }
        fun inspect(context: Context) = Snapshot(SearchAssistantAccess.inspect(context),
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED)
    }
}
