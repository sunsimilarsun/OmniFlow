package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.provider.Settings
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Bundle
import android.view.WindowManager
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
    // Flutter must use a translucent render surface for a transparent home.
    override fun getBackgroundMode(): FlutterActivityLaunchConfigs.BackgroundMode =
        FlutterActivityLaunchConfigs.BackgroundMode.transparent

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // System blur-behind is optional and supported on Android 12+.
        // When disabled by ROM or power saving, the UI keeps its acrylic tint.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val params = window.attributes
            params.blurBehindRadius = 26
            window.attributes = params
        }
    }

    private val channelName = "dev.omniflow/router"
    private val prohibited = setOf("javascript", "file", "data", "content", "intent", "shell")

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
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
