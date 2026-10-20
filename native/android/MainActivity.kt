package dev.omniflow.omniflow

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val channelName = "dev.omniflow/router"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getLaunchableApps" -> {
                        try {
                            result.success(listLaunchableApps())
                        } catch (e: Exception) {
                            result.error("APP_LIST_FAILED", e.message ?: "无法读取应用列表", null)
                        }
                    }
                    "openUrl" -> {
                        val url = call.argument<String>("url")
                        val targetPackage = call.argument<String>("packageName")
                        if (url.isNullOrBlank()) {
                            result.error("INVALID_URL", "URL 不能为空", null)
                        } else {
                            val uri = try { Uri.parse(url) } catch (e: Exception) { null }
                            if (uri == null ||
                                (uri.scheme != "https" && uri.scheme != "http") ||
                                uri.host.isNullOrBlank() || !uri.userInfo.isNullOrBlank()) {
                                result.error("INVALID_URL", "仅支持 HTTP(S) URL", null)
                            } else {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, uri)
                                    if (!targetPackage.isNullOrBlank()) {
                                        intent.setPackage(targetPackage)
                                    }
                                    // 刻意不增加自动回退；只执行调用方选择的目标。
                                    startActivity(intent)
                                    result.success(mapOf("status" to "launched"))
                                } catch (e: ActivityNotFoundException) {
                                    result.error("NO_HANDLER", "找不到可以处理此 URL 的 Activity", null)
                                } catch (e: SecurityException) {
                                    result.error("SECURITY", "Android 拒绝此启动请求", null)
                                } catch (e: Exception) {
                                    result.error("LAUNCH_FAILED", e.message ?: "启动失败", null)
                                }
                            }
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun listLaunchableApps(): List<Map<String, String>> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(
                query, PackageManager.ResolveInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(query, 0)
        }
        val unique = linkedMapOf<String, String>()
        for (entry in matches) {
            val packageName = entry.activityInfo?.packageName ?: continue
            if (packageName == this.packageName) continue
            val label = entry.loadLabel(packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: packageName
            unique.putIfAbsent(packageName, label)
        }
        return unique.entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
            .map { mapOf("label" to it.value, "packageName" to it.key) }
    }
}
