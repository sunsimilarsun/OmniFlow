package dev.omniflow.omniflow

import java.net.URI
import java.net.URLEncoder

/** Browser-only address/search policy. No app search, Core routes or shared preferences. */
object BrowserSearchPolicy {
    data class Engine(val id: String, val label: String, val template: String)
    val engines = listOf(
        Engine("bing", "必应", "https://www.bing.com/search?q="),
        Engine("baidu", "百度", "https://www.baidu.com/s?wd="),
        Engine("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=")
    )
    fun resolve(raw: String, engineId: String? = null, defaultEngineId: String = "bing"): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 16384 || text.any { it.isISOControl() }) return null
        if (text == "about:blank") return text
        val explicit = Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(text)
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            return validUrl(text)?.takeIf { engineId == null } ?: if (validUrl(text) == null) null else search(text, engineId ?: defaultEngineId)
        }
        val hostLike = text.none(Char::isWhitespace) && !text.contains('@') &&
            (text.substringBefore('/').contains('.') || text.startsWith("localhost:"))
        if (engineId == null && hostLike) return validUrl("https://$text")
        if (explicit || (text.none(Char::isWhitespace) && (text.contains("://") || text.contains('@')))) return null
        return search(text, engineId ?: defaultEngineId)
    }
    private fun search(text: String, engineId: String): String? {
        val engine = engines.firstOrNull { it.id == engineId } ?: return null
        return engine.template + URLEncoder.encode(text, "UTF-8")
    }
    private fun validUrl(raw: String): String? = try {
        val uri = URI(raw)
        raw.takeIf { uri.scheme.lowercase() in setOf("http", "https") &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535 &&
            raw.none { it.isWhitespace() || it.isISOControl() } }
    } catch (_: Exception) { null }
}
