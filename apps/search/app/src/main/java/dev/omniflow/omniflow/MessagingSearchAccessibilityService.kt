package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

class MessagingSearchAccessibilityService : AccessibilityService() {
    companion object {
        private const val TIMEOUT_MS = 10_000L
        private var connected: MessagingSearchAccessibilityService? = null
        internal val isConnected get() = connected != null
        internal fun cancelPending() { connected?.let { if (it.pending != null) it.cancel() } }

        internal fun startRecording(pkg: String, onEvent: (AccessibilityEvent, AccessibilityNodeInfo?) -> Unit,
                                    onEnd: () -> Unit): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            val service = connected ?: return false
            if (!SourceIconSpec.validPackage(pkg) || pkg == service.packageName || service.locked()) return false
            service.cancel()
            service.recording = Recording(pkg, SystemClock.uptimeMillis(), onEvent, onEnd)
            service.expiresAt = SystemClock.elapsedRealtime() + 60_000L
            service.setEventScope(pkg, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED)
            service.handler.postDelayed(service.expireRecording, 60_000L)
            return true
        }

        internal fun stopRecording() { connected?.let { if (it.recording != null) it.cancel() } }

        private fun openConfiguredHome(activity: Activity, target: MessagingSearchTarget): Boolean = try {
            activity.startActivity(Intent(Intent.ACTION_MAIN).setClassName(target.pkg, target.home)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: SecurityException) { false }
          catch (_: ActivityNotFoundException) { false }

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
                    val configuredHome = target.selectors?.homeClass?.isNotEmpty() == true && target.home != target.page
                    if (!configuredHome || !openConfiguredHome(activity, target)) {
                        val home = activity.packageManager.getLaunchIntentForPackage(target.pkg)
                        if (home?.component?.packageName != target.pkg) throw error
                        activity.startActivity(home)
                    }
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

    private data class Recording(val pkg: String, val startedAt: Long,
                                 val onEvent: (AccessibilityEvent, AccessibilityNodeInfo?) -> Unit, val onEnd: () -> Unit)

    private var recording: Recording? = null
    private val expireRecording = Runnable { cancel() }
    private val handler = Handler(Looper.getMainLooper())
    private var pending: MessagingSearchFill? = null
    private var expiresAt = 0L
    private val poll = Runnable { inspectWindow() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected?.cancel()
        connected = this
        setEventScope(null, 0)
    }

    private fun locked() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun setEventScope(pkg: String?, types: Int) {
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.packageNames = arrayOf(pkg ?: packageName)
        info.eventTypes = types
        serviceInfo = info
    }

    private fun begin(request: MessagingSearchFill) {
        pending = request
        setEventScope(request.target.pkg, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        expiresAt = SystemClock.elapsedRealtime() + TIMEOUT_MS
        handler.postDelayed(poll, 120L)
    }

    private fun cancel() {
        handler.removeCallbacks(poll)
        handler.removeCallbacks(expireRecording)
        pending = null
        val previous = recording
        recording = null
        setEventScope(null, 0)
        previous?.onEnd?.invoke()
    }

    @Suppress("DEPRECATION")
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        recording?.let { session ->
            if (event.packageName?.toString() != session.pkg || event.eventTime < session.startedAt) return
            if (locked() || SystemClock.elapsedRealtime() >= expiresAt) { cancel(); return }
            var root: AccessibilityNodeInfo? = null
            try {
                when (event.eventType) {
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> session.onEvent(event, null)
                    AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                        root = rootInActiveWindow
                        session.onEvent(event, root?.takeIf { it.packageName?.toString() == session.pkg && it.windowId == event.windowId })
                    }
                }
            } catch (_: IllegalStateException) {
                // The app replaced the selected node during the tap.
            } catch (_: SecurityException) {
                cancel()
            } finally { root?.recycle() }
            return
        }
        val request = pending ?: return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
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
        if (locked()) { cancel(); return }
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
