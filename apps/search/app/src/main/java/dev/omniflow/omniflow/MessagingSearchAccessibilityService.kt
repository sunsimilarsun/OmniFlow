package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

class MessagingSearchAccessibilityService : AccessibilityService() {
    companion object {
        private const val TIMEOUT_MS = 10_000L
        private var connected: MessagingSearchAccessibilityService? = null
        internal val isConnected get() = connected != null
        internal fun cancelPending() { connected?.cancel() }

        internal fun open(activity: Activity, target: MessagingSearchTarget, query: String) {
            check(Looper.myLooper() == Looper.getMainLooper())
            val service = connected
            service?.cancel()
            val request = service?.takeIf { query.isNotBlank() }?.let {
                MessagingSearchFill(target, query, SystemClock.uptimeMillis()).also(it::begin)
            }
            try {
                val direct = Intent(Intent.ACTION_MAIN).setClassName(target.pkg, target.page)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                var viaHome = false
                try {
                    activity.startActivity(direct)
                } catch (error: RuntimeException) {
                    if (error !is SecurityException && error !is ActivityNotFoundException) throw error
                    val home = activity.packageManager.getLaunchIntentForPackage(target.pkg)
                    if (home?.component?.packageName != target.pkg) throw error
                    activity.startActivity(home)
                    viaHome = true
                }
                val message = when {
                    request != null && viaHome -> "已打开${target.label}，也可手动点「搜索」继续填词"
                    query.isNotBlank() && request == null -> "请在${target.label}内输入关键词。可在 Search 设置的「权限与能力」开启搜索填词"
                    viaHome -> "请在${target.label}内点「搜索」"
                    else -> null
                }
                if (message != null) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            } catch (error: RuntimeException) {
                service?.cancel()
                throw error
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pending: MessagingSearchFill? = null
    private var expiresAt = 0L
    private val poll = Runnable { inspectWindow() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected?.cancel()
        connected = this
    }

    private fun begin(request: MessagingSearchFill) {
        pending = request
        expiresAt = SystemClock.elapsedRealtime() + TIMEOUT_MS
        handler.postDelayed(poll, 120L)
    }

    private fun cancel() {
        handler.removeCallbacks(poll)
        pending = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val request = pending ?: return
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventTime < request.startedAt) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        if (!request.windowChanged(pkg, cls, event.windowId)) {
            cancel()
            return
        }
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    @Suppress("DEPRECATION")
    private fun inspectWindow() {
        val request = pending ?: return
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) { cancel(); return }
        if (SystemClock.elapsedRealtime() >= expiresAt) {
            cancel()
            Toast.makeText(this, "未找到可填写的${request.target.label}搜索框，请在应用内输入", Toast.LENGTH_SHORT).show()
            return
        }
        val outcome = try {
            val root = rootInActiveWindow
            if (root == null) MessagingSearchFill.Result.WAIT
            else try { request.inspect(root, packageName) } finally { root.recycle() }
        } catch (_: IllegalStateException) {
            // Android may invalidate the node while replacing a window.
            MessagingSearchFill.Result.WAIT
        } catch (_: SecurityException) {
            // The system may revoke the service's window access during a pending request.
            MessagingSearchFill.Result.LEFT
        }
        if (outcome == MessagingSearchFill.Result.WAIT) handler.postDelayed(poll, 120L) else cancel()
    }

    override fun onInterrupt() = cancel()

    private fun disconnect() {
        cancel()
        if (connected === this) connected = null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
}
