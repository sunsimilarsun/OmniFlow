package dev.omniflow.omniflow

import android.net.Uri
import java.util.Locale

/**
 * WebView navigation is deliberately limited to HTTP(S).
 * External schemes require a separate, explicit user action in a later phase.
 * Never interpret an unsupported URL as a search query or launch another app.
 */
object BrowserUrlPolicy {
    const val BLANK = "about:blank"
    const val MAX_URL_LENGTH = 16384

    fun normalize(value: String?): String? {
        val input = value?.trim().orEmpty()
        if (input.length > MAX_URL_LENGTH) return null // Never truncate a signed query into a different URL.
        if (input.isEmpty()) return BLANK
        if (input == BLANK) return BLANK
        if (input.any { it.isWhitespace() || it.isISOControl() }) return null

        val candidate = if ("://" !in input && ":" !in input &&
            input.contains('.') && !input.startsWith('.')) {
            "https://" + input
        } else {
            input
        }

        val uri = try { Uri.parse(candidate) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val hostname = uri.host ?: return null
        if (hostname.isBlank() || hostname.any { it.isWhitespace() }) return null
        if (!uri.userInfo.isNullOrBlank()) return null
        return candidate
    }

    fun isNetworkUrl(value: String?): Boolean =
        normalize(value)?.let { it != BLANK } == true
}
