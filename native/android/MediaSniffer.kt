package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Passive HTTP(S) media candidate collector for one browser tab.
 * No disk/network IO, no remote JavaScript and no direct access to Views.
 * All request callbacks may arrive on WebView worker threads.
 */
class MediaSniffer {
    enum class Source { REQUEST, DOM, PROBE }

    data class Candidate(
        val url: String,
        val kind: String,
        val source: Source,
        val safeHeaders: Map<String, String> = emptyMap(),
        val evidence: String = ""
    )

    data class Potential(val url: String, val safeHeaders: Map<String, String>)
    data class Diagnostic(val host: String, val reason: String)
    private val potentials = LinkedHashMap<String, Potential>()
    private val diagnostics = LinkedHashMap<String, Diagnostic>()

    private val candidates = LinkedHashMap<String, Candidate>()

    @Synchronized
    fun clear() {
        candidates.clear()
        potentials.clear()
        diagnostics.clear()
    }

    /**
     * All request callbacks are passive. Only a subsequent user tap triggers
     * a limited probe of these already-observed, media-looking GET requests.
     */
    @Synchronized
    fun observePotentialRequest(
        url: String, mainFrame: Boolean, method: String,
        safeHeaders: Map<String, String> = emptyMap()
    ): Boolean {
        if (!MediaProbePolicy.couldContainMedia(url, method, mainFrame)) return false
        val safe = safeHttpUrl(url) ?: return false
        if (potentials.containsKey(safe) || potentials.size >= MediaProbePolicy.MAX_PENDING_REQUESTS) {
            return false
        }
        potentials[safe] = Potential(safe, safeHeaders.toMap())
        return true
    }

    @Synchronized
    fun probeTargets(): List<Potential> {
        val ordered = LinkedHashMap<String, Potential>()
        for (entry in rankedSnapshot()) {
            if (MediaProbePolicy.canProbe(entry.url)) {
                ordered[entry.url] = Potential(entry.url, entry.safeHeaders)
            }
        }
        for ((url, candidate) in potentials) ordered.putIfAbsent(url, candidate)
        return ordered.values.take(MediaProbePolicy.MAX_PROBES_PER_SCAN)
    }

    @Synchronized
    fun diagnostics(): List<Diagnostic> = diagnostics.values.toList()

    @Synchronized
    fun observeProbeResult(url: String, result: MediaProbePolicy.Result): Boolean {
        val safe = safeHttpUrl(url) ?: return false
        val potential = potentials[safe]
        val existing = candidates[safe]
        if (result.kind == null) {
            if (diagnostics.size < MediaProbePolicy.MAX_PROBES_PER_SCAN) {
                val host = try { URI(safe).host.orEmpty() } catch (_: Exception) { "" }
                diagnostics[safe] = Diagnostic(host, result.evidence)
            }
            return false
        }
        val kind = result.kind
        val label = result.evidence +
            (if (result.playlistType.isNotEmpty()) " · " + result.playlistType else "")
        if (existing == null && candidates.size >= MAX_CANDIDATES) return false
        candidates[safe] = Candidate(
            safe, kind, existing?.source ?: Source.PROBE,
            existing?.safeHeaders ?: potential?.safeHeaders ?: emptyMap(), label
        )
        diagnostics.remove(safe)
        return true
    }

    @Synchronized
    fun snapshot(): List<Candidate> = candidates.values.toList()

    @Synchronized
    fun rankedSnapshot(): List<Candidate> = candidates.values.sortedByDescending { entry ->
        val kind = when (entry.kind) {
            "HLS" -> 120
            "DASH" -> 115
            "VIDEO" -> 80
            "AUDIO" -> 40
            else -> 0
        }
        kind + (if (entry.evidence.isNotEmpty()) 30 else 0) +
            (if (entry.source == Source.DOM) 10 else 0)
    }

    /** Only media-looking request paths qualify; do not collect every subresource. */
    fun observeRequest(
        url: String,
        isMainFrame: Boolean,
        safeHeaders: Map<String, String> = emptyMap(),
        acceptHeader: String? = null
    ): Boolean {
        if (isMainFrame || isFragment(url)) return false
        val kind = detectKind(url) ?: kindFromAccept(acceptHeader) ?: return false
        return record(url, kind, Source.REQUEST, safeHeaders)
    }

    /** URLs come solely from user-triggered video/audio/source DOM inspection. */
    fun observeDom(
        url: String, hint: String, safeHeaders: Map<String, String> = emptyMap()
    ): Boolean {
        if (hint !in setOf("video", "audio", "source", "hls", "dash")) return false
        val kind = detectKind(url) ?: when (hint) {
            "audio" -> "AUDIO"
            "hls" -> "HLS"
            "dash" -> "DASH"
            else -> "VIDEO"
        }
        return record(url, kind, Source.DOM, safeHeaders)
    }

    @Synchronized
    private fun record(
        raw: String, kind: String, source: Source, safeHeaders: Map<String, String>
    ): Boolean {
        val url = safeHttpUrl(raw) ?: return false
        val existing = candidates[url]
        if (existing != null) {
            // A DOM-identified playing element is more meaningful than a request.
            if (source == Source.DOM || (existing.safeHeaders.isEmpty() && safeHeaders.isNotEmpty())) {
                candidates[url] = Candidate(
                    url, kind,
                    if (source == Source.DOM) source else existing.source,
                    if (safeHeaders.isNotEmpty()) safeHeaders.toMap() else existing.safeHeaders,
                    existing.evidence
                )
            }
            return false
        }
        if (candidates.size >= MAX_CANDIDATES) return false
        candidates[url] = Candidate(url, kind, source, safeHeaders.toMap())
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

        private val fragmentExtensions = setOf("ts", "m4s", "m4f", "cmfv", "cmfa", "vtt")
        fun isFragment(raw: String): Boolean {
            val url = safeHttpUrl(raw) ?: return false
            val ext = try { URI(url).path.lowercase(Locale.ROOT).substringAfterLast('.', "") }
                catch (_: Exception) { return false }
            return ext in fragmentExtensions
        }

        fun kindFromAccept(value: String?): String? {
            val accept = value?.lowercase(Locale.ROOT)?.take(256) ?: return null
            return when {
                "application/vnd.apple.mpegurl" in accept ||
                    "application/x-mpegurl" in accept -> "HLS"
                "application/dash+xml" in accept -> "DASH"
                "video/mp4" in accept || "video/webm" in accept -> "VIDEO"
                "audio/mpeg" in accept || "audio/mp4" in accept -> "AUDIO"
                else -> null
            }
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
