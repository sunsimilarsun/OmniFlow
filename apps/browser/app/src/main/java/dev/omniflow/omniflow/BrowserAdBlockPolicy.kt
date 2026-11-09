package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Conservative offline blocklist. Avoid generic /ads/ or substring matches:
 * false positives can break legitimate video, logins and checkout pages.
 *
 * No remote list download, DNS proxy, MITM, network permission changes,
 * Javascript interfaces, or modifications to the native Router launch path.
 */
internal object BrowserAdBlockPolicy {
    private val hosts = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "adnxs.com",
        "adsrvr.org",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "sharethrough.com",
        "smartadserver.com",
        "amazon-adsystem.com",
        "yieldmo.com",
        "smaato.net",
        "inmobi.com",
        "unityads.unity3d.com",
        "applovin.com",
        "media.net",
        "casalemedia.com",
        "lijit.com",
        "adsafeprotected.com"
    )

    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = URI(url.trim())
            if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) {
                return null
            }
            uri.host?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * WebView may call from its background IO thread. All arguments are
     * snapshots; this method must stay side-effect-free and thread-safe.
     */
    fun shouldBlock(
        pageUrl: String?,
        requestUrl: String?,
        isMainFrame: Boolean,
        enabled: Boolean
    ): Boolean {
        if (!enabled || isMainFrame) return false
        val pageHost = hostOf(pageUrl) ?: return false
        val requestHost = hostOf(requestUrl) ?: return false
        // A page opened on an ad provider still has to load its own assets.
        if (requestHost == pageHost || requestHost.endsWith(".$pageHost")) return false
        return hosts.any { requestHost == it || requestHost.endsWith(".$it") }
    }
}
