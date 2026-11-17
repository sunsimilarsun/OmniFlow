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

    data class Request(
        val candidates: List<Candidate>,
        val saveOnly: Boolean = false,
        val requestId: String = "",
    ) {
        override fun toString(): String = "BrowserRequest(candidates=${candidates.size}, saveOnly=$saveOnly)"
    }

    class Session internal constructor(
        val token: String,
        val candidates: List<Candidate>,
        val saveOnly: Boolean,
    ) {
        var currentIndex: Int = 0
            internal set
        val candidate: Candidate get() = candidates[currentIndex]
    }

    private data class Entry(val session: Session, val requestId: String, val created: Long, var claimed: Boolean = false)
    private val entries = linkedMapOf<String, Entry>()
    private const val WAITING_TTL_MS = 120_000L

    @Synchronized
    fun offer(request: Request, now: Long = SystemClock.elapsedRealtime()): String? {
        prune(now)
        if (request.candidates.size !in 1..5 || request.saveOnly && request.candidates.size != 1 ||
            entries.size >= 2 || request.requestId.isNotEmpty() && entries.values.any { it.requestId == request.requestId }) return null
        if (request.candidates.any { it.item.id != MediaAutoCache.identity(it.item.url, it.headers) } ||
            request.candidates.map { it.item.id }.distinct().size != request.candidates.size) return null
        val token = UUID.randomUUID().toString()
        val candidates = request.candidates.map { it.copy(headers = it.headers.toMap()) }
        entries[token] = Entry(Session(token, candidates, request.saveOnly), request.requestId, now)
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
