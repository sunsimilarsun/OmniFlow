package dev.omniflow.omniflow

/** Session-only request context. Never used by automatic probes, history, clipboard or external players. */
object BrowserPlaybackContext {
    private val limits = mapOf("User-Agent" to 384, "Referer" to 2048, "Origin" to 2048)

    /**
     * Cookie is supplied only after the user chooses playback, from CookieManager for this exact URL.
     * An observed Cookie/Authorization is deliberately ignored. pageUrl may be a frame document
     * only after BrowserMediaFrameSources has established its current navigation ownership.
     * Referer is retained only for that source origin; the V2 request must use the same origin.
     */
    fun capture(pageUrl: String, resourceUrl: String, observedHeaders: Map<String, String>,
        webViewUserAgent: String, cookie: String? = null): BrowserTrialPlaybackContract.RequestContext? {
        val page = BrowserTrialPlaybackContract.httpOrigin(pageUrl.substringBefore('#')) ?: return null
        val resource = BrowserTrialPlaybackContract.httpOrigin(resourceUrl) ?: return null
        val observed = sanitizeObservedHeaders(observedHeaders)
        val result = linkedMapOf<String, String>()
        val ua = observed["User-Agent"] ?: webViewUserAgent.takeIf { clean(it, 384) }
        ua?.let { result["User-Agent"] = it }
        if (page.startsWith("https://") && resource.startsWith("https://")) {
            val suppliedReferer = observedHeaders.keys.any { it.equals("Referer", true) }
            val referer = observed["Referer"]
            if (referer != null && BrowserTrialPlaybackContract.httpOrigin(referer) == page) {
                result["Referer"] = referer
            } else if (!suppliedReferer) result["Referer"] = page
            observed["Origin"]?.takeIf { it == page.removeSuffix("/") }?.let { result["Origin"] = it }
        }
        cookie?.takeIf { it.isNotEmpty() }?.let {
            if (!resource.startsWith("https://") || !clean(it, 4096))
                throw BrowserTrialPlaybackContract.InvalidRequest("context_unsupported")
            result["Cookie"] = it
        }
        if (result.isEmpty()) return null
        val context = BrowserTrialPlaybackContract.RequestContext(resource, result.toMap())
        // Use the same wire constraints now, rather than silently removing context at send time.
        BrowserTrialPlaybackContract.validate(BrowserTrialPlaybackContract.Request("context-check", page,
            listOf(BrowserTrialPlaybackContract.Candidate(resourceUrl, requestContext = context))))
        return context
    }

    private fun clean(value: String, limit: Int): Boolean = value.length in 1..limit && value.isNotBlank() &&
        value.none { it.code < 32 || it.code == 127 }

    /** Bounded observation evidence suitable for in-memory frame replay; never retains credentials. */
    internal fun sanitizeObservedHeaders(headers: Map<String, String>): Map<String, String> = buildMap {
        for ((canonical, limit) in limits) {
            val value = headers.entries.singleOrNull { it.key.equals(canonical, true) }?.value ?: continue
            if (!clean(value, limit)) continue
            if (canonical == "Referer" && !BrowserTrialPlaybackContract.validHttpUri(value)) continue
            if (canonical == "Origin" && BrowserTrialPlaybackContract.httpOrigin(value)?.removeSuffix("/") != value) continue
            put(canonical, value)
        }
    }

    /**
     * WebView IO callbacks can retain only bounded noncredential evidence from the current document.
     * Same URL in different observed authentication contexts must not share Referer/Origin/UA.
     */
    class Store {
        companion object { const val MAX_ENTRIES = 120 }
        private data class Key(val url: String, val context: String)
        private var epoch = 0L
        private val entries = LinkedHashMap<Key, Map<String, String>>()

        @Synchronized fun reset(generation: Long) { entries.clear(); epoch = generation }

        @Synchronized fun record(url: String, contextIdentity: String, generation: Long,
            headers: Map<String, String>): Boolean {
            if (generation != epoch || !BrowserTrialPlaybackContract.validHttpUri(url) ||
                contextIdentity.length > 256) return false
            val key = Key(url, contextIdentity)
            if (key !in entries && entries.size >= MAX_ENTRIES) return false
            val observed = sanitizeObservedHeaders(headers)
            if (observed.isEmpty()) return false
            entries[key] = observed.toMap()
            return true
        }

        @Synchronized fun headers(url: String, contextIdentity: String, generation: Long): Map<String, String> =
            if (generation == epoch) entries[Key(url, contextIdentity)]?.toMap().orEmpty() else emptyMap()

        @Synchronized override fun toString(): String = "PlaybackContextStore(entries=" + entries.size + ")"
    }
}
