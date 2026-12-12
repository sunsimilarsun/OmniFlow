package dev.omniflow.omniflow

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import java.util.UUID

/**
 * Validated browser capabilities stay in this process. Intents and session
 * commands carry only the random token; neither playlists nor saved state own
 * the request headers. The service, rather than an Activity, claims its lifetime.
 */
@OptIn(UnstableApi::class)
internal object MediaBrowserSessions {
    data class Candidate(
        val item: MediaPlaylistStore.Item,
        val headers: Map<String, String>,
        val prepare: (Context) -> Prepared,
    ) {
        override fun toString(): String = "BrowserCandidate(id=${item.id})"
    }

    /** close must release transport resources without blocking the main thread. */
    class Prepared(val factory: MediaSource.Factory, val media: MediaItem, val close: () -> Unit)

    data class PageResource(val id: String, val candidates: List<Candidate>) {
        override fun toString(): String = "BrowserPageResource(id=$id, candidates=${candidates.size})"
    }

    data class Request(
        val candidates: List<Candidate>,
        val saveOnly: Boolean = false,
        val requestId: String = "",
        val pageResources: List<PageResource> = emptyList(),
        val selectedResourceId: String? = null,
    ) {
        override fun toString(): String = "BrowserRequest(candidates=${candidates.size}, saveOnly=$saveOnly)"
    }

    class Session internal constructor(
        val token: String,
        val resources: List<PageResource>,
        val saveOnly: Boolean,
        initialResourceIndex: Int,
    ) {
        private val initialSaveResourceId = resources[initialResourceIndex].id
        private var initialSaveConsumed = false
        var resourceIndex: Int = initialResourceIndex
            internal set
        val resource: PageResource get() = resources[resourceIndex]
        val candidates: List<Candidate> get() = resource.candidates
        var currentIndex: Int = 0
            internal set
        val candidate: Candidate get() = candidates[currentIndex]

        /** Activity recreation/notification re-entry cannot move the original save intent to another resource. */
        @Synchronized internal fun consumeInitialSaveRequest(): Boolean {
            if (!saveOnly || initialSaveConsumed) return false
            initialSaveConsumed = true
            return resource.id == initialSaveResourceId && currentIndex == 0
        }
    }

    private data class Entry(val session: Session, val requestId: String, val created: Long, var claimed: Boolean = false)
    private val entries = linkedMapOf<String, Entry>()
    private const val WAITING_TTL_MS = 120_000L

    @Synchronized
    fun offer(request: Request, now: Long = SystemClock.elapsedRealtime()): String? {
        prune(now)
        if (request.candidates.size !in 1..5 || request.saveOnly && request.candidates.size != 1 ||
            entries.size >= 2 || request.requestId.isNotEmpty() && entries.values.any { it.requestId == request.requestId }) return null
        val resources = request.pageResources.ifEmpty { listOf(PageResource("selected", request.candidates)) }
        val selectedIndex = if (request.pageResources.isEmpty()) {
            if (request.selectedResourceId != null) return null
            0
        } else resources.indexOfFirst { it.id == request.selectedResourceId }.takeIf { it >= 0 } ?: return null
        if (resources.size !in 1..40 || resources.map { it.id }.distinct().size != resources.size ||
            resources.any { !it.id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) ||
                it.candidates.size !in 1..5 || it.candidates.any { c -> c.item.id != MediaAutoCache.identity(c.item.url, c.headers) } ||
                it.candidates.map { c -> c.item.id }.distinct().size != it.candidates.size }) return null
        if (resources[selectedIndex].candidates.map { it.item to it.headers } != request.candidates.map { it.item to it.headers }) return null
        val token = UUID.randomUUID().toString()
        val copied = resources.map { resource -> resource.copy(candidates = resource.candidates.map { it.copy(headers = it.headers.toMap()) }) }
        entries[token] = Entry(Session(token, copied, request.saveOnly, selectedIndex), request.requestId, now)
        return token
    }

    @Synchronized
    fun peek(token: String, now: Long = SystemClock.elapsedRealtime()): Session? {
        prune(now)
        return entries[token]?.session
    }

    @Synchronized
    fun claim(token: String, now: Long = SystemClock.elapsedRealtime()): Session? {
        prune(now)
        val entry = entries[token]?.takeUnless { it.claimed } ?: return null
        entry.claimed = true
        return entry.session
    }

    @Synchronized fun release(token: String) { entries.remove(token) }
    private fun prune(now: Long) { entries.entries.removeAll { !it.value.claimed && now - it.value.created >= WAITING_TTL_MS } }
    @Synchronized internal fun clearForTests() { entries.clear() }
}
