package dev.omniflow.omniflow

/**
 * A bounded, navigation-owned set of documents observed in the current frame tree.
 * Register only FRAME_SCAN_JS results whose owner/generation the Activity has checked.
 * A media row or a foreign Referer is never sufficient to register a document.
 */
class BrowserMediaFrameSources(private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
    companion object {
        const val MAX_FRAMES = 32
        const val MAX_FRAME_DEPTH = 3
        const val MAX_PENDING = 120
        const val PENDING_TTL_MS = 15_000L
    }

    data class Frame(val documentUrl: String, val parentDocumentUrl: String)

    data class Observation(
        val url: String,
        val method: String = "GET",
        val accept: String? = null,
        val headers: Map<String, String> = emptyMap(),
        val contextIdentity: String = "",
        val generation: Long = 0L,
        val isMainFrame: Boolean = false
    ) {
        override fun toString(): String = "FrameObservation(generation=$generation)"
    }

    data class ResolvedObservation(val observation: Observation, val sourceDocumentUrl: String) {
        override fun toString(): String = "ResolvedFrameObservation(generation=${observation.generation})"
    }

    private data class Document(val url: String, val parent: String, val depth: Int)
    private data class Pending(val observation: Observation, val addedAt: Long)
    private data class PendingKey(val url: String, val contextIdentity: String, val method: String)
    private var epoch = 0L
    private var top = ""
    private val documents = linkedMapOf<String, Document>()
    private val pending = linkedMapOf<PendingKey, Pending>()

    @Synchronized fun reset(pageUrl: String, generation: Long) {
        epoch = generation
        top = canonical(pageUrl).orEmpty()
        documents.clear()
        pending.clear()
        if (top.isNotEmpty()) documents[top] = Document(pageUrl.substringBefore('#'), "", 0)
    }

    /** Replaces the frame snapshot, so a removed frame does not keep authorizing requests. */
    @Synchronized fun register(frames: List<Frame>, generation: Long): Int {
        if (generation != epoch || top.isEmpty()) return 0
        val next = linkedMapOf(top to documents.getValue(top))
        val rows = frames.take(MAX_FRAMES).mapNotNull {
            val url = canonical(it.documentUrl) ?: return@mapNotNull null
            val parent = canonical(it.parentDocumentUrl) ?: return@mapNotNull null
            if (url == top || url == parent) null else
                Triple(url, parent, it.documentUrl.substringBefore('#'))
        }
        // Parent-before-child output is normal; bounded passes also handle unordered snapshots.
        repeat(MAX_FRAME_DEPTH) {
            for (frame in rows) {
                if (frame.first in next || next.size > MAX_FRAMES) continue
                val parent = next[frame.second] ?: continue
                if (parent.depth >= MAX_FRAME_DEPTH) continue
                next[frame.first] = Document(documents[frame.first]?.url ?: frame.third,
                    frame.second, parent.depth + 1)
            }
        }
        documents.clear()
        documents.putAll(next)
        expirePending()
        return documents.size - 1
    }

    /**
     * A missing Referrer retains the prior top-document best-effort behavior. An origin-only
     * Referrer may identify a frame only if exactly one registered document owns that origin.
     */
    @Synchronized fun resolve(referer: String?, generation: Long): String? {
        if (generation != epoch || top.isEmpty()) return null
        if (referer == null) return documents.getValue(top).url
        val ref = canonical(referer) ?: return null
        val origin = BrowserTrialPlaybackContract.httpOrigin(ref) ?: return null
        if (ref == origin || ref == origin.removeSuffix("/")) {
            return documents.values.filter { BrowserTrialPlaybackContract.httpOrigin(it.url) == origin }
                .singleOrNull()?.url
        }
        return documents[ref]?.url
    }

    /** Exact document identity only; unlike Referer resolution, an origin cannot imply a frame. */
    @Synchronized fun currentDocument(documentUrl: String, generation: Long): String? =
        if (generation == epoch) canonical(documentUrl)?.let { documents[it]?.url } else null

    @Synchronized fun contains(documentUrl: String, generation: Long): Boolean =
        currentDocument(documentUrl, generation) != null

    /**
     * Buffers callers' media-shaped observations; non-GET methods are negative evidence only.
     * Replaying a record never authorizes a request or changes its original method to GET.
     */
    @Synchronized fun defer(observation: Observation): Boolean {
        if (observation.generation != epoch || top.isEmpty() || observation.isMainFrame ||
            observation.contextIdentity.length > 256) return false
        if (observation.method.length !in 1..16 ||
            observation.method.any { it !in 'A'..'Z' && it !in 'a'..'z' }) return false
        val method = observation.method.uppercase(java.util.Locale.ROOT)
        val url = observation.url.substringBefore('#')
            .takeIf(BrowserTrialPlaybackContract::validHttpUri) ?: return false
        val refs = observation.headers.entries.filter { it.key.equals("Referer", true) }
        val ref = refs.singleOrNull()?.value ?: return false
        if (canonical(ref) == null || resolve(ref, epoch) != null) return false
        if (observation.accept?.let { it.length > 384 || it.any { c -> c.code < 32 || c.code == 127 } } == true)
            return false
        expirePending()
        val key = PendingKey(url, observation.contextIdentity, method)
        if (key in pending) return false
        if (pending.size >= MAX_PENDING) return false
        val headers = BrowserPlaybackContext.sanitizeObservedHeaders(observation.headers)
        if (headers["Referer"] == null) return false
        // Document matching must not rewrite or combine differently spelled signed request URLs.
        pending[key] = Pending(observation.copy(url = url, method = method, headers = headers.toMap()), nowMillis())
        return true
    }

    /** Resolved records are consumed once. Ineligible records expire rather than becoming probes. */
    @Synchronized fun replay(generation: Long): List<ResolvedObservation> {
        if (generation != epoch) return emptyList()
        expirePending()
        val result = mutableListOf<ResolvedObservation>()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            val source = resolve(entry.observation.headers["Referer"], generation) ?: continue
            result += ResolvedObservation(entry.observation.copy(headers = entry.observation.headers.toMap()), source)
            iterator.remove()
        }
        return result
    }

    /**
     * Call only for a WebView-confirmed same-document navigation, before resetting its epoch.
     * A request may arrive before the UI history callback, but only an exact full Referer for
     * the new, same-origin top document can cross that boundary. Known frames cannot transfer.
     * The caller must bind a fresh context and generation after reset; credentials never transfer.
     */
    @Synchronized fun takePendingForNavigation(newDocument: String, generation: Long): List<Observation> {
        if (generation != epoch || top.isEmpty()) return emptyList()
        val target = canonical(newDocument) ?: return emptyList()
        if (target in documents || originOnly(target) ||
            BrowserTrialPlaybackContract.httpOrigin(target) != BrowserTrialPlaybackContract.httpOrigin(top))
            return emptyList()
        expirePending()
        val result = mutableListOf<Observation>()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val observation = iterator.next().value.observation
            val referer = observation.headers["Referer"] ?: continue
            if (originOnly(referer) || canonical(referer) != target) continue
            result += observation.copy(contextIdentity = "",
                headers = BrowserPlaybackContext.sanitizeObservedHeaders(observation.headers))
            iterator.remove()
        }
        // Record POST/HEAD negative evidence before any GET candidate may start verification.
        return result.sortedBy { if (it.method == "GET") 1 else 0 }
    }

    private fun originOnly(raw: String): Boolean = runCatching {
        val uri = java.net.URI(raw)
        (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null
    }.getOrDefault(false)

    private fun expirePending() {
        val now = nowMillis()
        pending.entries.removeAll {
            val age = now - it.value.addedAt
            age < 0L || age >= PENDING_TTL_MS
        }
    }

    /** No decoding or path normalization: %2F, dot segments and signed query values stay distinct. */
    private fun canonical(raw: String): String? = runCatching {
        val value = raw.substringBefore('#')
        if (!BrowserTrialPlaybackContract.validHttpUri(value)) null else
            java.net.URI(value).toASCIIString().replace(Regex("%[a-fA-F0-9]{2}")) { it.value.uppercase() }
    }.getOrNull()

    @Synchronized override fun toString(): String =
        "MediaFrameSources(documents=${documents.size}, pending=${pending.size})"
}
