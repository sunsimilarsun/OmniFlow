package dev.omniflow.modules

import dev.omniflow.omniflow.AiZipScreen
import dev.omniflow.omniflow.HostedModuleJob
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.RouterAiDraftPort
import dev.omniflow.omniflow.RouterAiDraftPortAdapter
import dev.omniflow.omniflow.ZipHostedModuleEntrypointV1
import dev.omniflow.omniflow.ZipModuleProviderEntrypointV1

/**
 * Fixed Core13 ZIP class name. No second Android Activity or Dart AOT.
 * Core owns registration, signature verification, screen/job hosts and routes.
 */
class HostedModuleEntry : ZipHostedModuleEntrypointV1, ZipModuleProviderEntrypointV1 {
    override val moduleId: String = "ai"
    override fun selfTest(): String = "OMNIFLOW_HOSTED_V1:ai"

    override fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen {
        require(route in setOf("chat", "history", "settings")) { "UNSUPPORTED_AI_ROUTE" }
        return AiZipScreen(host, route)
    }

    // Chat completions are foreground UI operations, not background jobs.
    override fun createJob(action: String): HostedModuleJob? = null
    override fun createAiDraftPort(): RouterAiDraftPort = RouterAiDraftPortAdapter()
}
