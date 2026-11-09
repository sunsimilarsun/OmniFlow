package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Passive HTTP(S) media candidate collector for one browser tab.
 * No disk/network IO, no remote JavaScript and no direct access to Views.
 * All request callbacks may arrive on WebView worker threads.
 */
class MediaSniffer {
    enum class Source { REQUEST, DOM, PROBE, MANIFEST }
    enum class Status(val label: String) {
        UNVERIFIED("资源未验证"), VERIFIED("有限验证通过"), EXPIRED("链接失效"),
        NEEDS_CONTEXT("需要登录或来源上下文"), WEB_ONLY("仅网页内可播"),
        PROTECTED("受保护内容"), UNSUPPORTED("当前暂不支持")
    }

    data class Candidate(
        val url: String,
        val kind: String,
        val source: Source,
        val safeHeaders: Map<String, String> = emptyMap(),
        val evidence: String = "",
        val status: Status = Status.UNVERIFIED,
        val pageUrl: String = "",
        val contextIdentity: String = "",
        val pageGeneration: Long = 0L,
        val mimeType: String? = null,
        val sizeBytes: Long? = null,
        val durationSeconds: Double? = null,
        val variants: List<BrowserMediaManifest.Variant> = emptyList(),
        val parentId: String? = null,
        val resolution: String? = null
    ) {
        val id: String get() = key(url, contextIdentity)
        val canHandoff: Boolean get() = status == Status.VERIFIED && safeHttpUrl(url) != null
    }

    data class Potential(val url: String, val safeHeaders: Map<String, String>,
        val contextIdentity: String = "", val pageGeneration: Long = 0L)
    data class Diagnostic(val host: String, val reason: String, val status: Status = Status.UNVERIFIED)
    private val potentials = LinkedHashMap<String, Potential>()
    private val diagnostics = LinkedHashMap<String, Diagnostic>()

    private val candidates = LinkedHashMap<String, Candidate>()
    private val fragments = linkedSetOf<String>()
    private val protectedUrls = linkedSetOf<String>()
    private var pageProtected = false
    @Volatile private var epoch = 0L
    private var page = ""

    fun generation(): Long = epoch

    @Synchronized
    fun beginPage(pageUrl: String): Long {
        epoch++
        candidates.clear(); potentials.clear(); diagnostics.clear(); fragments.clear(); protectedUrls.clear()
        pageProtected = false
        page = safeHttpUrl(pageUrl).orEmpty()
        return epoch
    }

    @Synchronized
    fun clear() {
        beginPage("")
    }

    /**
     * All request callbacks are passive. Only a subsequent user tap triggers
     * a limited probe of these already-observed, media-looking GET requests.
     */
    @Synchronized
    fun observePotentialRequest(
        url: String, mainFrame: Boolean, method: String,
        safeHeaders: Map<String, String> = emptyMap(),
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (!MediaProbePolicy.couldContainMedia(url, method, mainFrame)) return false
        val safe = safeHttpUrl(url) ?: return false
        val id = key(safe, contextIdentity)
        if (expectedGeneration != epoch || id in fragments ||
            potentials.containsKey(id) || potentials.size >= MediaProbePolicy.MAX_PENDING_REQUESTS) {
            return false
        }
        potentials[id] = Potential(safe, MediaRequestContext.safeHeaders(safeHeaders), contextIdentity, epoch)
        return true
    }

    @Synchronized
    fun canProbe(url: String, contextIdentity: String, expectedGeneration: Long): Boolean {
        if (expectedGeneration != epoch || pageProtected || url in protectedUrls || !MediaProbePolicy.canProbe(url)) return false
        val safe = safeHttpUrl(url) ?: return false
        val id = key(safe, contextIdentity)
        if (id in fragments) return false
        val candidate = candidates[id]
        if (candidate == null && id !in potentials) return false
        return candidate?.status !in setOf(Status.PROTECTED, Status.WEB_ONLY, Status.UNSUPPORTED)
    }

    @Synchronized
    fun probeTargets(): List<Potential> {
        val ordered = LinkedHashMap<String, Potential>()
        for (entry in rankedSnapshot()) {
            if (entry.status != Status.VERIFIED && canProbe(entry.url, entry.contextIdentity, epoch)) {
                ordered[entry.id] = Potential(entry.url, entry.safeHeaders, entry.contextIdentity, epoch)
            }
        }
        for ((id, candidate) in potentials) {
            if (candidates[id]?.status != Status.VERIFIED && canProbe(candidate.url, candidate.contextIdentity, epoch))
                ordered.putIfAbsent(id, candidate)
        }
        return ordered.values.take(MediaProbePolicy.MAX_PROBES_PER_SCAN)
    }

    @Synchronized
    fun diagnostics(): List<Diagnostic> = diagnostics.values.toList()

    @Synchronized
    fun observeProbeResult(url: String, result: MediaProbePolicy.Result,
        contextIdentity: String = "", expectedGeneration: Long = generation()): Boolean {
        val safe = safeHttpUrl(url) ?: return false
        if (expectedGeneration != epoch) return false
        val id = key(safe, contextIdentity)
        if (id in fragments) return false
        val potential = potentials[id]
        val existing = candidates[id]
        if (existing?.status == Status.PROTECTED || pageProtected || safe in protectedUrls) return false
        if (result.kind == null) {
            if (diagnostics.size < MediaProbePolicy.MAX_PROBES_PER_SCAN) {
                val host = try { URI(safe).host.orEmpty() } catch (_: Exception) { "" }
                diagnostics[id] = Diagnostic(host, result.evidence, result.state)
            }
            if (existing != null) candidates[id] = existing.copy(status = result.state, evidence = result.evidence)
            return false
        }
        val kind = result.kind
        val label = result.evidence +
            (if (result.playlistType.isNotEmpty()) " · " + result.playlistType else "")
        if (existing == null && candidates.size >= MAX_CANDIDATES) return false
        val manifest = result.manifest
        candidates[id] = Candidate(
            safe, kind, existing?.source ?: Source.PROBE,
            existing?.safeHeaders ?: potential?.safeHeaders ?: emptyMap(), label,
            result.state, page, contextIdentity, epoch, result.mimeType, result.sizeBytes,
            manifest?.durationSeconds, manifest?.variants.orEmpty(), existing?.parentId, existing?.resolution
        )
        if (result.state == Status.PROTECTED) {
            protectedUrls += safe
            for ((candidateId, candidate) in candidates.toMap()) {
                if (candidate.url == safe || candidateId == existing?.parentId || candidate.parentId == id)
                    candidates[candidateId] = candidate.copy(status = Status.PROTECTED,
                        evidence = "该资源或同组清单含保护信息；保持网页内播放")
            }
        }
        diagnostics.remove(id)
        if (manifest != null) {
            for (fragment in manifest.segmentUrls) {
                val fragmentId = key(fragment, contextIdentity)
                fragments += fragmentId
                candidates.remove(fragmentId); potentials.remove(fragmentId)
            }
            for (variant in manifest.variants) {
                val variantId = key(variant.url, contextIdentity)
                val previous = candidates[variantId]
                if (previous == null && candidates.size >= MAX_CANDIDATES) break
                val inheritedState = if (result.state == Status.PROTECTED) Status.PROTECTED else Status.UNVERIFIED
                candidates[variantId] = previous?.copy(parentId = id, resolution = variant.resolution,
                    status = if (inheritedState == Status.PROTECTED) inheritedState else previous.status)
                    ?: Candidate(variant.url, "HLS", Source.MANIFEST,
                        MediaRequestContext.forRedirect(result.effectiveHeaders,
                            result.finalUrl ?: safe, variant.url),
                        "主清单声明的清晰度；尚未验证该子清单", inheritedState,
                        page, contextIdentity, epoch, "application/vnd.apple.mpegurl", parentId = id,
                        resolution = variant.resolution)
            }
        }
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
        acceptHeader: String? = null,
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (isFragment(url) || (isMainFrame && detectKind(url) == null)) return false
        val kind = detectKind(url) ?: kindFromAccept(acceptHeader) ?: return false
        return record(url, kind, Source.REQUEST, safeHeaders, contextIdentity, expectedGeneration)
    }

    /** URLs come solely from user-triggered video/audio/source DOM inspection. */
    fun observeDom(
        url: String, hint: String, safeHeaders: Map<String, String> = emptyMap(),
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (hint !in setOf("video", "audio", "source", "hls", "dash", "protected", "blob")) return false
        if (url.startsWith("blob:")) return recordWebOnly(url, contextIdentity, expectedGeneration, hint == "protected")
        if (isFragment(url)) return false
        val kind = detectKind(url) ?: when (hint) {
            "audio" -> "AUDIO"
            "hls" -> "HLS"
            "dash" -> "DASH"
            else -> "VIDEO"
        }
        val changed = record(url, kind, Source.DOM, safeHeaders, contextIdentity, expectedGeneration)
        if (hint == "protected") markProtected(url, contextIdentity, expectedGeneration)
        return changed
    }

    @Synchronized
    private fun recordWebOnly(raw: String, contextIdentity: String, expectedGeneration: Long, protected: Boolean): Boolean {
        if (expectedGeneration != epoch || raw.length > MAX_URL_LENGTH) return false
        val id = key(raw, contextIdentity)
        if (protected) {
            // A protected MSE element cannot safely be mapped to one of its observed HTTP fragments.
            pageProtected = true
            for ((candidateId, candidate) in candidates.toMap())
                candidates[candidateId] = candidate.copy(status = Status.PROTECTED,
                    evidence = "本页含受保护的 blob/MSE；尚不能安全区分独立资源，保持网页内播放")
        }
        if (id in candidates) return false
        if (candidates.size >= MAX_CANDIDATES) return false
        candidates[id] = Candidate(raw, "WEB", Source.DOM, evidence =
            if (protected) "网页播放器已关联受保护媒体；不导出密钥" else
                "blob/MSE 是网页内地址；尚未找到并验证可独立使用的 HTTP(S) 资源",
            status = if (protected || pageProtected) Status.PROTECTED else Status.WEB_ONLY,
            pageUrl = page, contextIdentity = contextIdentity, pageGeneration = epoch)
        return true
    }

    @Synchronized
    private fun markProtected(raw: String, contextIdentity: String, expectedGeneration: Long) {
        if (expectedGeneration != epoch) return
        val url = safeHttpUrl(raw) ?: return
        protectedUrls += url
        for ((id, entry) in candidates.toMap()) if (entry.url == url)
            candidates[id] = entry.copy(status = Status.PROTECTED,
                evidence = "网页播放器已关联受保护媒体；所有相同地址上下文均禁止交接")
    }

    @Synchronized
    private fun record(
        raw: String, kind: String, source: Source, safeHeaders: Map<String, String>,
        contextIdentity: String, expectedGeneration: Long
    ): Boolean {
        val url = safeHttpUrl(raw) ?: return false
        val id = key(url, contextIdentity)
        if (expectedGeneration != epoch || id in fragments) return false
        val headers = MediaRequestContext.safeHeaders(safeHeaders)
        val existing = candidates[id]
        if (existing != null) {
            // A DOM-identified playing element is more meaningful than a request.
            if (source == Source.DOM || (existing.safeHeaders.isEmpty() && safeHeaders.isNotEmpty())) {
                val effectiveKind = if (existing.status == Status.VERIFIED ||
                    (existing.kind in setOf("HLS", "DASH") && kind in setOf("VIDEO", "AUDIO"))) existing.kind else kind
                candidates[id] = existing.copy(kind = effectiveKind,
                    source = if (source == Source.DOM) source else existing.source,
                    safeHeaders = if (headers.isNotEmpty()) headers else existing.safeHeaders)
            }
            return false
        }
        if (candidates.size >= MAX_CANDIDATES) return false
        candidates[id] = Candidate(url, kind, source, headers,
            status = if (pageProtected || url in protectedUrls) Status.PROTECTED else Status.UNVERIFIED, pageUrl = page,
            contextIdentity = contextIdentity, pageGeneration = epoch)
        return true
    }

    companion object {
        const val MAX_CANDIDATES = 40
        const val MAX_URL_LENGTH = 2048
        private fun key(url: String, context: String): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest((url + "\u0000" + context).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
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
                    uri.rawUserInfo != null || uri.port > 65535 || uri.port == 0 || uri.port < -1) null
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
              var found = [], seen = Object.create(null), inspected = 0, frames = 0;
              function scan(doc, depth) {
              var nodes = doc.querySelectorAll('video,audio,source');
              for (var i = 0; i < nodes.length && inspected < 120; i++, inspected++) {
                var el = nodes[i];
                var raw = el.currentSrc || el.src || el.getAttribute('src');
                if (!raw) continue;
                try {
                  var parsed = new URL(raw, doc.baseURI);
                  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:' && parsed.protocol !== 'blob:') continue;
                  var href = parsed.href;
                  if (href.length > 2048 || seen[href]) continue;
                  seen[href] = true;
                  var type = (el.getAttribute('type') || '').toLowerCase();
                  var protectedMedia = !!el.mediaKeys || !!(el.parentElement && el.parentElement.mediaKeys);
                  var hint = protectedMedia ? 'protected' : parsed.protocol === 'blob:' ? 'blob' : type.indexOf('mpegurl') >= 0 ? 'hls' :
                    type.indexOf('dash+xml') >= 0 ? 'dash' :
                    (el.tagName.toLowerCase() === 'audio' ? 'audio' :
                      (el.tagName.toLowerCase() === 'source' ? 'source' : 'video'));
                  found.push({url: href, hint: hint});
                  if (found.length >= 40) return;
                } catch (_) {}
              }
              if (depth < 2 && frames < 4 && found.length < 40) {
                var children = doc.querySelectorAll('iframe');
                for (var j = 0; j < children.length && frames < 4; j++) {
                  frames++;
                  try { if (children[j].contentDocument) scan(children[j].contentDocument, depth + 1); } catch (_) {}
                }
              }
              }
              // Fresh snapshots see dynamically inserted media. Cross-origin frames remain inaccessible.
              // Never hook fetch/XHR/MediaSource or install a privileged native bridge.
              scan(document, 0);
              return JSON.stringify(found);
            })()
        """.trimIndent()
    }
}
