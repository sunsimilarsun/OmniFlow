package dev.omniflow.modules

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.omniflow.omniflow.HostedModuleJob
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.NativeTodoSearchPort
import dev.omniflow.omniflow.NativeTodoSearchPortAdapter
import dev.omniflow.omniflow.TodoHomeSourcePort
import dev.omniflow.omniflow.TodoHomeSourcePortAdapter
import dev.omniflow.omniflow.TodoHostedScreen
import dev.omniflow.omniflow.TodoReminders
import dev.omniflow.omniflow.ZipHostedModuleEntrypointV1
import dev.omniflow.omniflow.ZipModuleProviderEntrypointV1
import dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1

/**
 * Fixed Core ABI class identity for signed Todo ZIP. No Dart AOT or additional
 * APK components are loaded. The predeclared receiver remains an actual
 * BroadcastReceiver and is NEVER represented by ModuleHostService.
 */
class HostedModuleEntry : ZipHostedModuleEntrypointV1,
    ZipModuleProviderEntrypointV1, ZipSystemHostedModuleEntrypointV1 {
    override val moduleId: String = "todo"
    override fun selfTest(): String = "OMNIFLOW_HOSTED_V1:todo"

    override fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen {
        require(route in setOf("list", "detail", "reminders")) { "UNSUPPORTED_TODO_ROUTE" }
        return TodoHostedScreen(host, route)
    }

    /** The only job is an explicit, capped maintenance pass; alarms stay Android-owned. */
    override fun createJob(action: String): HostedModuleJob? =
        if (action == "reconcile") object : HostedModuleJob {
            override fun run(context: Context, opaqueToken: String) {
                val offset = if (opaqueToken.startsWith("offset_"))
                    opaqueToken.removePrefix("offset_").toIntOrNull() ?: return
                else 0
                if (offset !in 0..50000) return
                TodoReminders.reconcileBounded(context, offset, 128)
            }
        } else null

    override fun createTodoSearchPort(): NativeTodoSearchPort = NativeTodoSearchPortAdapter()
    override fun createTodoHomePort(): TodoHomeSourcePort = TodoHomeSourcePortAdapter()

    /** Only API 28+ may instantiate the ZIP receiver through AppComponentFactory.
     * Core independently re-verifies the ZIP and checks the receiver class type.
     */
    override fun hostReady(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return try {
            val component = ComponentName(context.packageName,
                "dev.omniflow.omniflow.TodoAlarmReceiver")
            @Suppress("DEPRECATION")
            val info = context.packageManager.getReceiverInfo(
                component, PackageManager.MATCH_DISABLED_COMPONENTS)
            info.name == component.className
        } catch (_: Exception) { false }
    }
}
