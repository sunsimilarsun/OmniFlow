package dev.omniflow.media

import java.util.UUID

/** Credentials never enter saved state, a database, a download record or a reusable playlist. */
internal object MediaTrialSessionStore {
    private data class Entry(val request: MediaTrialPlaybackContract.Request, val created: Long, var claimed: Boolean)
    private val entries = linkedMapOf<String, Entry>()
    private const val WAITING_TTL_MS = 120_000L
    @Synchronized fun offer(request: MediaTrialPlaybackContract.Request, now: Long = android.os.SystemClock.elapsedRealtime()): String? {
        prune(now)
        if (entries.size >= 2 || entries.values.any { it.request.requestId == request.requestId }) return null
        val token = UUID.randomUUID().toString()
        entries[token] = Entry(request, now, false)
        return token
    }
    @Synchronized fun claim(token: String, now: Long = android.os.SystemClock.elapsedRealtime()): MediaTrialPlaybackContract.Request? {
        prune(now)
        val entry = entries[token]?.takeUnless { it.claimed } ?: return null
        entry.claimed = true
        return entry.request
    }
    @Synchronized fun release(token: String) { entries.remove(token) }
    private fun prune(now: Long) { entries.entries.removeAll { !it.value.claimed && now - it.value.created >= WAITING_TTL_MS } }
    @Synchronized internal fun clearForTests() { entries.clear() }
}
