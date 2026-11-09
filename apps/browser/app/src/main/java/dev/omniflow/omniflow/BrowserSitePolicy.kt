package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/** Site grants bind scheme/host/port and only the active top-level secure document. */
object BrowserSitePolicy {
    const val VIDEO = "android.webkit.resource.VIDEO_CAPTURE"
    const val AUDIO = "android.webkit.resource.AUDIO_CAPTURE"
    const val LOCATION = "location"
    fun origin(value: String?): String? = try {
        val uri = URI(value ?: "")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || host.isNullOrEmpty() || uri.rawUserInfo != null || uri.port !in -1..65535) null
        else {
            val port = if (uri.port == -1 || scheme == "https" && uri.port == 443 || scheme == "http" && uri.port == 80) "" else ":${uri.port}"
            "$scheme://$host$port"
        }
    } catch (_: Exception) { null }
    fun canRequest(origin: String?, activePage: String?): Boolean {
        val request = origin(origin) ?: return false
        return request.startsWith("https://") && request == origin(activePage)
    }
    fun allowedResources(resources: Array<String>): List<String> = resources.distinct().filter { it == VIDEO || it == AUDIO }
}
