package dev.omniflow.omniflow

import java.net.URI

/** One observed main-document request may cross exactly one matching navigation boundary. */
internal class BrowserMainMediaNavigation(private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
    companion object {
        const val TTL_MS = 15_000L
        // Matching only: keep the observed URL and its signed query unchanged for playback.
        private fun matchUrl(raw: String): String? = runCatching {
            val value = raw.substringBefore('#')
            if (!BrowserTrialPlaybackContract.validHttpUri(value)) null else
                URI(value).toASCIIString().replace(Regex("%[a-fA-F0-9]{2}")) { it.value.uppercase() }
        }.getOrNull()
        internal fun sameUrl(first: String, second: String): Boolean =
            matchUrl(first)?.let { it == matchUrl(second) } == true
        private fun sourceMatches(referer: String, document: String): Boolean {
            if (sameUrl(referer, document)) return true
            val origin = BrowserTrialPlaybackContract.httpOrigin(referer) ?: return false
            return referer in setOf(origin, origin.removeSuffix("/")) &&
                origin == BrowserTrialPlaybackContract.httpOrigin(document)
        }
    }

    private data class Pending(val observation: BrowserMediaFrameSources.Observation,
        val source: String?, val at: Long)
    private var epoch = 0L
    private var document = ""
    private var previousDocument = ""
    private var transferredEpoch: Long? = null
    private var transferredAt = 0L
    private var pending: Pending? = null
    private var current: BrowserMediaFrameSources.ResolvedObservation? = null
    private var nonGet = ""
    private var requestedPreview: Pair<String, Long>? = null
    private var previewDocument = ""
    data class Change(val generation: Long, val matchesCurrent: Boolean,
        val resolved: BrowserMediaFrameSources.ResolvedObservation?,
        val revoked: BrowserMediaFrameSources.ResolvedObservation?)

    /** Ordinary resets discard everything; only onPageStarted may adopt a pending actual request. */
    @Synchronized fun reset(url: String, generation: Long, navigation: Boolean = false): BrowserMediaFrameSources.ResolvedObservation? {
        val before = epoch
        val saved = pending
        previewDocument = requestedPreview?.takeIf { navigation && generation == before + 1 &&
            (nowMillis() - it.second) in 0 until TTL_MS && sameUrl(it.first, url) }?.first.orEmpty()
        requestedPreview = null
        previousDocument = if (navigation && generation == before + 1) document else ""
        transferredEpoch = if (previousDocument.isNotEmpty()) before else null
        transferredAt = nowMillis()
        epoch = generation
        document = url.substringBefore('#')
        pending = null; current = null; nonGet = ""
        if (!navigation || saved == null || saved.observation.generation != before || generation != before + 1 ||
            !fresh(saved) || !sameUrl(saved.observation.url, document)) return null
        return bind(saved.copy(observation = saved.observation.copy(generation = generation)))
    }

    /** A directory href is navigation evidence, not proof that its response is a media file. */
    @Synchronized fun expectPreview(url: String) {
        requestedPreview = url.takeIf { matchUrl(it) != null }?.let { it to nowMillis() }
    }

    @Synchronized fun awaitingPreviewPlayer(url: String, generation: Long): Boolean =
        generation == epoch && sameUrl(url, previewDocument)

    /** Only a current actual media element can promote this exact preview URL; history cannot. */
    @Synchronized fun confirmPreviewPlayer(url: String, generation: Long): BrowserMediaFrameSources.ResolvedObservation? {
        if (!awaitingPreviewPlayer(url, generation) || knownNonGet(url, generation)) return null
        previewDocument = ""
        return observed(url, generation)
    }

    @Synchronized fun observe(observation: BrowserMediaFrameSources.Observation,
        knownSource: String?): BrowserMediaFrameSources.ResolvedObservation? = observeChange(observation, knownSource)?.resolved

    @Synchronized fun observeChange(observation: BrowserMediaFrameSources.Observation,
        knownSource: String?): Change? {
        if (!observation.isMainFrame || MediaSniffer.detectKind(observation.url) == null ||
            observation.contextIdentity.length > 256) return null
        val matchesCurrent = sameUrl(observation.url, document)
        // An IO callback already captured before onPageStarted can finish just after it.
        if (observation.generation != epoch &&
            !(observation.generation == transferredEpoch && matchesCurrent &&
                (nowMillis() - transferredAt) in 0 until TTL_MS)) return null
        val method = observation.method.uppercase()
        if (method.length !in 1..16 || method.any { it !in 'A'..'Z' }) return null
        val headers = BrowserPlaybackContext.sanitizeObservedHeaders(observation.headers)
        val referer = headers["Referer"]
        val source = knownSource?.takeIf { referer != null && sourceMatches(referer, it) }
            ?: previousDocument.takeIf { matchesCurrent && referer != null && it.isNotEmpty() &&
                (nowMillis() - transferredAt) in 0 until TTL_MS && sourceMatches(referer, it) }
        val saved = Pending(observation.copy(method = method, generation = epoch, headers = headers), source, nowMillis())
        // Non-GET replaces an earlier pending GET instead of letting the earlier method survive.
        pending = saved
        val previous = current.takeIf { matchesCurrent && method != "GET" }
        return Change(epoch, matchesCurrent, if (matchesCurrent) bind(saved) else null, previous)
    }

    private fun fresh(value: Pending): Boolean = (nowMillis() - value.at) in 0 until TTL_MS

    private fun bind(value: Pending): BrowserMediaFrameSources.ResolvedObservation? {
        if (!fresh(value)) return null
        if (value.observation.method != "GET") { nonGet = value.observation.url; current = null; return null }
        nonGet = ""
        val resolved = BrowserMediaFrameSources.ResolvedObservation(value.observation, value.source ?: document)
        current = resolved
        return resolved
    }

    /** This is an exact candidate capability, never registration of the previous page as a frame. */
    @Synchronized fun source(url: String, context: String, generation: Long): String? = current?.takeIf {
        generation == epoch && it.observation.generation == generation && it.observation.url == url &&
            it.observation.contextIdentity == context && sameUrl(it.observation.url, document)
    }?.sourceDocumentUrl

    @Synchronized fun observed(url: String, generation: Long): BrowserMediaFrameSources.ResolvedObservation? =
        current?.takeIf { generation == epoch && sameUrl(it.observation.url, url) && sameUrl(url, document) }

    @Synchronized fun knownNonGet(url: String, generation: Long): Boolean = generation == epoch &&
        (sameUrl(nonGet, url) || pending?.let { fresh(it) && it.observation.method != "GET" && sameUrl(it.observation.url, url) } == true)

    /** DOM serialization may percent-encode a Unicode main-document URL. No frame trust is widened. */
    @Synchronized fun currentDocument(raw: String, generation: Long): String? = document.takeIf {
        generation == epoch && current != null && sameUrl(raw, it)
    }
}
