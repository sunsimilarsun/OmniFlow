package dev.omniflow.modules

import dev.omniflow.omniflow.HostedModuleJob
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.RssDomain
import dev.omniflow.omniflow.RssNativeScreen
import dev.omniflow.omniflow.RssRefresh
import dev.omniflow.omniflow.ZipHostedModuleEntrypointV1
import android.content.Context

/**
 * Fixed class required by Core 13 (no Dart AOT, WebView, or dynamic components).
 * Only RSS-owned screens and the bounded refresh task are exposed.
 */
class HostedModuleEntry : ZipHostedModuleEntrypointV1 {
    override val moduleId: String get() = "rss"

    override fun selfTest(): String {
        check(RssDomain.identity("https://example.com/rss.xml").length == 32)
        return "OMNIFLOW_HOSTED_V1:rss"
    }

    override fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen {
        require(route in setOf("feeds", "article", "sources", "cards")) { "UNSUPPORTED_RSS_ROUTE" }
        return RssNativeScreen(host, route)
    }

    override fun createJob(action: String): HostedModuleJob? =
        if (action == "refresh") object : HostedModuleJob {
            override fun run(context: Context, opaqueToken: String) {
                RssRefresh.run(context, opaqueToken)
            }
        } else null
}
