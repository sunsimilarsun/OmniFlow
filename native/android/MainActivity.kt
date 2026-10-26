package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.provider.Settings
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Bundle
import io.flutter.embedding.android.FlutterActivityLaunchConfigs
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    companion object {
        const val EXTRA_DESTINATION = "dev.omniflow.workspace.destination"
    }
    // Flutter must use a translucent render surface for a transparent home.
    override fun getBackgroundMode(): FlutterActivityLaunchConfigs.BackgroundMode =
        FlutterActivityLaunchConfigs.BackgroundMode.transparent

    override fun onCreate(savedInstanceState: Bundle?) {
        // An Activity created with an opaque launch theme can remain opaque
        // even when Flutter's NormalTheme later becomes transparent.
        // Explicitly keep the decor transparent before attaching Flutter.
        window.setBackgroundDrawableResource(android.R.color.transparent)
        super.onCreate(savedInstanceState)
        // Do NOT force FLAG_BLUR_BEHIND: some ROMs render a black backdrop.
        // Flutter's bounded glass surfaces remain translucent without it.
    }

    // Reused Flutter host only handles settings; native BrowserActivity
    // owns all browser tabs and WebView state.
    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        flutterEngine?.let { engine ->
            MethodChannel(engine.dartExecutor.binaryMessenger, channelName)
                .invokeMethod(
                    when (newIntent.getStringExtra(EXTRA_DESTINATION)) {
                        "info_hub" -> "openInfoHubFromNative"
                        "mail" -> "openMailFromNative"
                        else -> "openSettingsFromNative"
                    },
                    null
                )
        }
    }

    private val localSearch by lazy { SystemSearchBridge(this) }

    override fun onRequestPermissionsResult(requestCode: Int,
        permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        localSearch.onPermissionsResult(requestCode, permissions, grantResults)
    }

    private val channelName = "dev.omniflow/router"
    private val prohibited = setOf("javascript", "file", "data", "content", "intent", "shell")

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                if (localSearch.handle(call, result)) return@setMethodCallHandler
                when (call.method) {
                    "getWorkspaceDestination" ->
                        result.success(intent?.getStringExtra(EXTRA_DESTINATION))
                    "updateHomeRss" -> {
                        HomeSnapshotStore.updateRss(this,
                            call.argument<List<String>>("titles") ?: emptyList(),
                            call.argument<Long>("updated") ?: 0L)
                        result.success(null)
                    }
                    "updateHomeMail" -> {
                        HomeSnapshotStore.updateUnread(this,
                            call.argument<String>("provider") ?: "",
                            call.argument<Int>("unread") ?: -1,
                            call.argument<Long>("updated") ?: 0L)
                        result.success(null)
                    }
                    "getRouterAutoKeyboard" -> result.success(
                        getSharedPreferences("omniflow_router_ui", MODE_PRIVATE)
                            .getBoolean("auto_show_keyboard", true)
                    )
                    "setRouterAutoKeyboard" -> {
                        val enabled = call.argument<Boolean>("enabled")
                        if (enabled == null) {
                            result.error("INVALID_ARGUMENT", "缺少键盘启动设置", null)
                        } else {
                            getSharedPreferences("omniflow_router_ui", MODE_PRIVATE)
                                .edit().putBoolean("auto_show_keyboard", enabled).apply()
                            result.success(null)
                        }
                    }
                    "getAccessibilityServiceStatus" -> try {
                        val target = ComponentName(this, OmniFlowAccessibilityService::class.java)
                        val registered = try {
                            if (Build.VERSION.SDK_INT >= 33) {
                                packageManager.getServiceInfo(target,
                                    PackageManager.ComponentInfoFlags.of(0L))
                            } else {
                                @Suppress("DEPRECATION")
                                packageManager.getServiceInfo(target, 0)
                            }
                            true
                        } catch (e: NameNotFoundException) { false }
                        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE)
                            as AccessibilityManager
                        val enabled = registered &&
                            manager.getEnabledAccessibilityServiceList(
                                AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                                    val si = info.resolveInfo?.serviceInfo
                                    si != null && si.packageName == packageName &&
                                        si.name == target.className
                                }
                        result.success(mapOf("registered" to registered, "enabled" to enabled))
                    } catch (e: Exception) {
                        result.error("ACCESSIBILITY_STATUS_FAILED",
                            e.message ?: "无法检查无障碍服务状态", null)
                    }
                    "openHomePreview" -> try {
                        // Explicit preview only; never request HOME role here.
                        startActivity(Intent(this, OmniHomeActivity::class.java).apply {
                            putExtra(OmniHomeActivity.EXTRA_PREVIEW, true)
                        })
                        result.success(null)
                    } catch (error: Exception) {
                        result.error("HOME_PREVIEW_FAILED",
                            error.message ?: "无法预览桌面", null)
                    }
                    "openRssReader" -> try {
                        val raw = call.argument<String>("url") ?: ""
                        val normalized = BrowserUrlPolicy.normalize(raw)
                        if (normalized == null || !normalized.startsWith("https://")) {
                            result.error("INVALID_URL", "阅读模式仅支持 HTTPS 文章", null)
                        } else {
                            startActivity(Intent(this, BrowserActivity::class.java).apply {
                                putExtra(BrowserActivity.EXTRA_URL, normalized)
                                putExtra(BrowserActivity.EXTRA_OPEN_READER, true)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                            })
                            result.success(null)
                        }
                    } catch (_: Exception) {
                        result.error("READER_FAILED", "无法打开阅读模式", null)
                    }
                    "openNativeBrowser" -> try {
                        // Explicit tap in Settings. This does not create WebView
                        // in Flutter or Router; BrowserActivity owns the workspace.
                        startActivity(Intent(this, BrowserActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        })
                        result.success(null)
                    } catch (error: Exception) {
                        result.error("BROWSER_LAUNCH_FAILED",
                            error.message ?: "无法打开内置浏览器", null)
                    }
                    "openAccessibilitySettings" -> try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        result.success(null)
                    } catch (e: Exception) {
                        result.error("SETTINGS_FAILED",
                            e.message ?: "无法打开无障碍设置", null)
                    }
                    "getLaunchableApps" -> try {
                        result.success(listLaunchableApps())
                    } catch (e: Exception) {
                        result.error("APP_LIST_FAILED", e.message ?: "无法读取应用列表", null)
                    }
                    "openUrl", "openActivity" -> {
                        val targetPackage = call.argument<String>("packageName")
                        val targetClass = call.argument<String>("targetClass")
                        val url = call.argument<String>("url")
                        if (call.method == "openActivity" &&
                            (targetPackage.isNullOrBlank() || targetClass.isNullOrBlank())) {
                            result.error("INVALID_TARGET", "打开 Activity 需要包名和类名", null)
                            return@setMethodCallHandler
                        }
                        val uri = if (call.method == "openUrl") try {
                            Uri.parse(url ?: "")
                        } catch (e: Exception) { null } else null
                        if (call.method == "openUrl" &&
                            (url.isNullOrBlank() || uri == null || uri.scheme.isNullOrBlank() ||
                             uri.scheme!!.lowercase() in prohibited ||
                             ((uri.scheme == "http" || uri.scheme == "https") && uri.host.isNullOrBlank()) ||
                             !uri.userInfo.isNullOrBlank())) {
                            result.error("INVALID_URL", "不支持此 URL / Scheme", null)
                            return@setMethodCallHandler
                        }
                        if (!targetClass.isNullOrBlank() && targetPackage.isNullOrBlank()) {
                            result.error("INVALID_TARGET", "显式 Activity 需要目标应用包名", null)
                            return@setMethodCallHandler
                        }
                        try {
                            val intent = if (call.method == "openActivity") Intent(Intent.ACTION_MAIN)
                                else Intent(Intent.ACTION_VIEW, uri)
                            if (!targetClass.isNullOrBlank() && !targetPackage.isNullOrBlank()) {
                                intent.setClassName(targetPackage, targetClass)
                            } else if (!targetPackage.isNullOrBlank()) {
                                intent.setPackage(targetPackage)
                            }
                            // 刻意不增加自动回退：只执行用户指定的目标。
                            startActivity(intent)
                            result.success(mapOf("status" to "launched"))
                        } catch (e: ActivityNotFoundException) {
                            result.error("NO_HANDLER", "指定 Activity 未找到或 App 无法处理该 URL", null)
                        } catch (e: SecurityException) {
                            result.error("SECURITY", "Android 拒绝启动：Activity 可能未导出或无权限", null)
                        } catch (e: Exception) {
                            result.error("LAUNCH_FAILED", e.message ?: "启动失败", null)
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun listLaunchableApps(): List<Map<String, String>> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(query, 0)
        }
        val unique = linkedMapOf<String, String>()
        for (entry in matches) {
            val name = entry.activityInfo?.packageName ?: continue
            if (name == this.packageName) continue
            val label = entry.loadLabel(packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: name
            unique.putIfAbsent(name, label)
        }
        return unique.entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
            .map { mapOf("label" to it.value, "packageName" to it.key) }
    }
}
