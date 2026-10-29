package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import android.provider.CalendarContract
import android.provider.ContactsContract
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * User-initiated local search only. No persistent index, no telemetry, no
 * background scan, no READ_* permission requests until the user taps Enable.
 */
class SystemSearchBridge(private val activity: Activity) {
    companion object {
        fun supports(method: String): Boolean = method == "searchLocalContent" ||
            method == "requestLocalPermission" || method == "openLocalResult"
    }
    private val requestCode = 3047
    private var pending: MethodChannel.Result? = null
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { command ->
        Thread(command, "omniflow-legacy-local-search").apply { isDaemon = true }
    }
    @Volatile private var closed = false

    fun close() {
        closed = true
        worker.shutdownNow()
        pending?.error("HOST_CLOSED", "本机搜索工作区已关闭", null)
        pending = null
    }

    fun handle(call: MethodCall, result: MethodChannel.Result): Boolean {
        when (call.method) {
            "searchLocalContent" -> {
                val query = (call.argument<String>("query") ?: "").trim().take(120)
                if (closed) {
                    result.error("HOST_CLOSED", "工作区已关闭", null)
                    return true
                }
                if (query.isEmpty()) {
                    result.success(mapOf("items" to emptyList<Any>(),
                        "contactsGranted" to granted(Manifest.permission.READ_CONTACTS),
                        "calendarGranted" to granted(Manifest.permission.READ_CALENDAR)))
                    return true
                }
                // Compatibility MethodChannel is NOT a second search engine. Use
                // the same native app matcher and user-enabled scopes as Router,
                // keeping B05 content/detail routes owned by the Router surface.
                try {
                    worker.execute {
                        val outcome = runCatching {
                            val scopes = OmniUiPreferences.read(activity.applicationContext)
                                .scopes.copy(content = false, memos = false, todos = false)
                            val native = NativeLocalSearch.search(
                                activity.applicationContext, query, scopes = scopes)
                            mapOf("items" to native.items.mapNotNull { item ->
                                if (item.kind !in setOf("app", "contact", "calendar"))
                                    return@mapNotNull null
                                buildMap<String, Any> {
                                    put("kind", item.kind)
                                    put("title", item.title)
                                    put("subtitle", item.subtitle)
                                    item.packageName?.let { put("packageName", it) }
                                    item.id?.let { put("id", it) }
                                }
                            }, "contactsGranted" to native.contactsGranted,
                                "calendarGranted" to native.calendarGranted,
                                "appsDiscovered" to native.appsDiscovered,
                                "appsEnabled" to native.appsEnabled,
                                "appDiscoveryStatus" to native.appDiscoveryStatus)
                        }
                        main.post {
                            if (closed || activity.isFinishing || activity.isDestroyed) return@post
                            outcome.onSuccess { result.success(it) }
                                .onFailure { result.error("LOCAL_SEARCH_FAILED",
                                    "本机搜索暂不可用，请重试", null) }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    result.error("HOST_CLOSED", "本机搜索工作区已关闭", null)
                }
                return true
            }
            "requestLocalPermission" -> {
                val kind = call.argument<String>("kind")
                val permission = when (kind) {
                    "contact" -> Manifest.permission.READ_CONTACTS
                    "calendar" -> Manifest.permission.READ_CALENDAR
                    else -> {
                        result.error("INVALID_PERMISSION", "仅支持联系人和日历授权", null)
                        return true
                    }
                }
                if (granted(permission)) {
                    result.success(true)
                } else if (pending != null) {
                    result.error("REQUEST_PENDING", "已有授权请求等待处理", null)
                } else {
                    pending = result
                    activity.requestPermissions(arrayOf(permission), requestCode)
                }
                return true
            }
            "openLocalResult" -> {
                val kind = call.argument<String>("kind")
                val id = call.argument<Number>("id")?.toLong()
                val pkg = call.argument<String>("packageName")
                try {
                    val intent = when (kind) {
                        "app" -> {
                            if (pkg.isNullOrBlank() || !isLaunchable(pkg)) {
                                result.error("NO_HANDLER", "应用不可用或已卸载", null)
                                return true
                            }
                            activity.packageManager.getLaunchIntentForPackage(pkg)
                                ?: throw IllegalArgumentException("应用没有可用启动入口")
                        }
                        "contact" -> {
                            if (!granted(Manifest.permission.READ_CONTACTS) ||
                                id == null || id <= 0) {
                                result.error("PERMISSION_REQUIRED", "请先授权联系人访问", null)
                                return true
                            }
                            Intent(Intent.ACTION_VIEW,
                                ContentUris.withAppendedId(
                                    ContactsContract.Contacts.CONTENT_URI, id))
                        }
                        "calendar" -> {
                            if (!granted(Manifest.permission.READ_CALENDAR) ||
                                id == null || id <= 0) {
                                result.error("PERMISSION_REQUIRED", "请先授权日历访问", null)
                                return true
                            }
                            Intent(Intent.ACTION_VIEW,
                                ContentUris.withAppendedId(
                                    CalendarContract.Events.CONTENT_URI, id))
                        }
                        else -> {
                            result.error("INVALID_RESULT", "不支持的搜索结果类型", null)
                            return true
                        }
                    }
                    activity.startActivity(intent)
                    result.success(null)
                } catch (e: SecurityException) {
                    result.error("SECURITY", "系统拒绝打开此项目", null)
                } catch (e: Exception) {
                    result.error("NO_HANDLER", e.message ?: "无法打开此项目", null)
                }
                return true
            }
        }
        return false
    }

    fun onPermissionsResult(code: Int, permissions: Array<out String>,
                            grants: IntArray): Boolean {
        if (code != requestCode) return false
        val callback = pending
        pending = null
        callback?.success(grants.isNotEmpty() && grants[0] == PackageManager.PERMISSION_GRANTED)
        return true
    }

    private fun granted(permission: String) =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun launchableApps(): Map<String, String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            activity.packageManager.queryIntentActivities(
                launcher, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.queryIntentActivities(launcher, 0)
        }
        val unique = linkedMapOf<String, String>()
        for (entry in matches) {
            val pkg = entry.activityInfo?.packageName ?: continue
            if (pkg == activity.packageName) continue
            val label = entry.loadLabel(activity.packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: pkg
            unique.putIfAbsent(pkg, label)
        }
        return unique
    }

    private fun isLaunchable(pkg: String): Boolean = launchableApps().containsKey(pkg)

}
