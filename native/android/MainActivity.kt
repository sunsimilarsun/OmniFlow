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
    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dev.omniflow/router")
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getLaunchableApps" -> {
                        try {
                            val request = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            val matches = if (Build.VERSION.SDK_INT >= 33) {
                                packageManager.queryIntentActivities(request, PackageManager.ResolveInfoFlags.of(0L))
                            } else {
                                @Suppress("DEPRECATION")
                                packageManager.queryIntentActivities(request, 0)
                            }
                            val apps = linkedMapOf<String, String>()
                            for (item in matches) {
                                val packageName = item.activityInfo?.packageName ?: continue
                                if (packageName != this.packageName) {
                                    apps.putIfAbsent(packageName,
                                        item.loadLabel(packageManager)?.toString() ?: packageName)
                                }
                            }
                            result.success(apps.entries.sortedBy { it.value }.map {
                                mapOf("packageName" to it.key, "label" to it.value)
                            })
                        } catch (e: Exception) {
                            result.error("APP_LIST_FAILED", e.message, null)
                        }
                    }
                    "openUrl" -> {
                        val value = call.argument<String>("url") ?: ""
                        val target = call.argument<String>("packageName")
                        val uri = try { Uri.parse(value) } catch (e: Exception) { null }
                        if (uri == null || (uri.scheme != "http" && uri.scheme != "https") ||
                            uri.host.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) {
                            result.error("INVALID_URL", "仅支持有效 HTTP(S) URL", null)
                        } else {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, uri)
                                if (!target.isNullOrBlank()) intent.setPackage(target)
                                startActivity(intent)
                                result.success(mapOf("status" to "launched"))
                            } catch (e: ActivityNotFoundException) {
                                result.error("NO_HANDLER", "目标 App 不支持该 URL 或未安装", null)
                            } catch (e: SecurityException) {
                                result.error("SECURITY", "系统拒绝启动此操作", null)
                            } catch (e: Exception) {
                                result.error("LAUNCH_FAILED", e.message, null)
                            }
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }
}
