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

    enum class Admission { ACCEPTED, DUPLICATE, SATURATED }

    /**
     * Distinguish an existing pending save from a saturated admission queue.
     * Both avoid sending AddDownload, but only DUPLICATE may report a preexisting
     * download. SATURATED must tell the user to retry instead of opening player.
     */
    @Synchronized
    fun admit(id: String, nowMs: Long): Admission {
        if (id.isEmpty()) return Admission.SATURATED
        recent.entries.removeAll { (_, started) ->
            nowMs < started || nowMs - started >= ttlMs
        }
        if (recent.containsKey(id)) return Admission.DUPLICATE
        // Never evict a live token just to admit another resource: that could
        // allow a rapid repeat before DownloadIndex publishes the first task.
        if (recent.size >= maxPending) return Admission.SATURATED
        recent[id] = nowMs
        return Admission.ACCEPTED
    }

    /** Compatibility helper for callers that only need yes/no admission. */
    fun claim(id: String, nowMs: Long): Boolean =
        admit(id, nowMs) == Admission.ACCEPTED

    @Synchronized
    fun release(id: String) {
        recent.remove(id)
    }
}
