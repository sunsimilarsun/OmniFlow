package dev.omniflow.modules

import android.content.Context
import dev.omniflow.actions.ActionsZipScreen
import dev.omniflow.actions.ActionsZipStore
import dev.omniflow.omniflow.HostedModuleJob
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.ZipHostedModuleEntrypointV1

/** Fixed class identity from Core 13; no AI, Dart or dynamic class-name registry. */
class HostedModuleEntry : ZipHostedModuleEntrypointV1 {
    override val moduleId: String get() = "actions"

    override fun selfTest(): String = "OMNIFLOW_HOSTED_V1:actions"

    override fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen {
        require(route in setOf("review", "runs", "flows")) { "UNSUPPORTED_ROUTE" }
        return ActionsZipScreen(host, route)
    }

    override fun createJob(action: String): HostedModuleJob? =
        if (action == "reconcile") object : HostedModuleJob {
            override fun run(context: Context, opaqueToken: String) {
                // Core validates the opaque token. We do not use it as an action
                // id, approval, cursor or replay authorization.
                ActionsZipStore(context).reconcile()
            }
        } else null
}
