package dev.omniflow.omniflow

/**
 * Guards the short interval between sendAddDownload() and DownloadManager
 * publishing its new task. The persisted DownloadIndex remains authoritative.
 *
 * In-memory only; an unsuccessful service call releases its admission token.
 */
class MediaPendingSaveGuard(
    private val ttlMs: Long = 30_000L,
    private val maxPending: Int = 64
) {
    init {
        require(ttlMs > 0L) { "ttlMs must be positive" }
        require(maxPending > 0) { "maxPending must be positive" }
    }

    private val recent = LinkedHashMap<String, Long>()

    @Synchronized
    fun claim(id: String, nowMs: Long): Boolean {
        if (id.isEmpty()) return false
        recent.entries.removeAll { (_, started) ->
            nowMs < started || nowMs - started >= ttlMs
        }
        if (recent.containsKey(id)) return false
        // Do not evict a still-live token to accept another resource. That
        // would allow a rapid repeat of the evicted download to be requeued
        // before DownloadIndex has published the first request.
        if (recent.size >= maxPending) return false
        recent[id] = nowMs
        return true
    }

    @Synchronized
    fun release(id: String) {
        recent.remove(id)
    }
}
