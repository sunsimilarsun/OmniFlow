package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Passive HTTP(S) media candidate collector for one browser tab.
 * No disk/network IO, no remote JavaScript and no direct access to Views.
 * All request callbacks may arrive on WebView worker threads.
 */
class MediaSniffer {
    enum class Source { REQUEST, DOM }

    data class Candidate(val url: String, val kind: String, val source: Source)

    private val candidates = LinkedHashMap<String, Candidate>()

    @Synchronized
    fun clear() = candidates.clear()

    @Synchronized
    fun snapshot(): List<Candidate> = candidates.values.toList()

    /** Only media-looking request paths qualify; do not collect every subresource. */
    fun observeRequest(url: String, isMainFrame: Boolean): Boolean {
        if (isMainFrame) return false
        val kind = detectKind(url) ?: return false
        return record(url, kind, Source.REQUEST)
    }

    /** URLs come solely from user-triggered video/audio/source DOM inspection. */
    fun observeDom(url: String, hint: String): Boolean {
        if (hint !in setOf("video", "audio", "source", "hls", "dash")) return false
        val kind = detectKind(url) ?: when (hint) {
            "audio" -> "AUDIO"
            "hls" -> "HLS"
            "dash" -> "DASH"
            else -> "VIDEO"
        }
        return record(url, kind, Source.DOM)
    }

    @Synchronized
    private fun record(raw: String, kind: String, source: Source): Boolean {
        val url = safeHttpUrl(raw) ?: return false
        val existing = candidates[url]
        if (existing != null) {
            // A DOM-identified playing element is more meaningful than a request.
            if (source == Source.DOM && existing.source != Source.DOM) {
                candidates[url] = Candidate(url, kind, source)
            }
            return false
        }
        if (candidates.size >= MAX_CANDIDATES) return false
        candidates[url] = Candidate(url, kind, source)
        return true
    }

    companion object {
        const val MAX_CANDIDATES = 40
        const val MAX_URL_LENGTH = 2048
        private val extensions = mapOf(
            "m3u8" to "HLS",
            "mpd" to "DASH",
            "mp4" to "VIDEO",
            "m4v" to "VIDEO",
            "webm" to "VIDEO",
            "mp3" to "AUDIO",
            "m4a" to "AUDIO",
            "aac" to "AUDIO",
            "ogg" to "AUDIO",
            "oga" to "AUDIO",
            "wav" to "AUDIO"
        )

        /** Strict scheme/host validation; userinfo and fragment are not forwarded. */
        fun safeHttpUrl(raw: String): String? {
            if (raw.length > MAX_URL_LENGTH || raw.isBlank() ||
                raw.any { it <= ' ' || it == '\u007f' }) return null
            return try {
                val uri = URI(raw)
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                if (scheme !in listOf("https", "http") || uri.host.isNullOrBlank() ||
                    uri.rawUserInfo != null || uri.port > 65535) null
                else raw.substringBefore('#')
            } catch (_: Exception) {
                null
            }
        }

        fun detectKind(raw: String): String? {
            val url = safeHttpUrl(raw) ?: return null
            val path = try { URI(url).path.lowercase(Locale.ROOT) } catch (_: Exception) { return null }
            val suffix = path.substringAfterLast('.', "")
            // Never label HLS .ts segments or generic CDN/API requests as a video.
            return extensions[suffix]
        }

        /** DOM inspection only when the user taps '媒体'; returns a JSON string. */
        val DOM_SCAN_JS = """
            (function() {
              var found = [], seen = Object.create(null);
              var nodes = document.querySelectorAll('video,audio,source');
              for (var i = 0; i < nodes.length && i < 120; i++) {
                var el = nodes[i];
                var raw = el.currentSrc || el.src || el.getAttribute('src');
                if (!raw) continue;
                try {
                  var parsed = new URL(raw, document.baseURI);
                  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') continue;
                  var href = parsed.href;
                  if (href.length > 2048 || seen[href]) continue;
                  seen[href] = true;
                  var type = (el.getAttribute('type') || '').toLowerCase();
                  var hint = type.indexOf('mpegurl') >= 0 ? 'hls' :
                    type.indexOf('dash+xml') >= 0 ? 'dash' :
                    (el.tagName.toLowerCase() === 'audio' ? 'audio' :
                      (el.tagName.toLowerCase() === 'source' ? 'source' : 'video'));
                  found.push({url: href, hint: hint});
                  if (found.length >= 40) break;
                } catch (_) {}
              }
              return JSON.stringify(found);
            })()
        """.trimIndent()
    }
}
