package dev.omniflow.home

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

internal enum class LaunchResult { OPENED, MISSING, BLOCKED, FAILED }

/** Called only by a button press. No scans at startup, on resume or on restore. */
internal class ToolLauncher(private val activity: Activity) {
    fun open(tool: Tool): LaunchResult {
        val target = tool.packageName
        val candidate = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(target)
        return try {
            val pm = activity.packageManager
            // The query always has a fixed package and a launcher category.
            @Suppress("DEPRECATION")
            val matches = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(candidate, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                pm.queryIntentActivities(candidate, 0)
            }
            val info = matches.mapNotNull { it.activityInfo }
                .firstOrNull {
                    it.packageName == target && it.exported && it.enabled &&
                        it.applicationInfo?.enabled == true && it.name.isNotBlank()
                } ?: return LaunchResult.MISSING
            val component = ComponentName(target, info.name)
            // Start a fresh, explicit launcher intent. No incoming data, grants or extras.
            val launch = Intent.makeMainActivity(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            activity.startActivity(launch)
            LaunchResult.OPENED
        } catch (_: ActivityNotFoundException) {
            LaunchResult.MISSING
        } catch (_: SecurityException) {
            LaunchResult.BLOCKED
        } catch (_: RuntimeException) {
            LaunchResult.FAILED
        }
    }
}
