package dev.omniflow.media

/** One explicit queue: automatic replacement is allowed only before a candidate starts playing. */
internal class MediaTrialPlaybackState(val count: Int) {
    init { require(count in 1..5) }
    enum class Phase { IDLE, PREPARING, PLAYING, PAUSED, FAILED, COMPLETE, CLOSED }
    var index = -1; private set
    var epoch = 0L; private set
    var phase = Phase.IDLE; private set
    var started = false; private set
    var reason = ""; private set
    private var closed = false

    fun begin(): Long? {
        if (closed || phase != Phase.IDLE) return null
        return select(0)
    }
    private fun select(next: Int): Long {
        index = next; epoch++; started = false; reason = ""; phase = Phase.PREPARING
        return epoch
    }
    fun playing(token: Long): Boolean {
        if (token != epoch || closed || phase !in setOf(Phase.PREPARING, Phase.PLAYING)) return false
        started = true; phase = Phase.PLAYING; return true
    }
    /** Returns the next epoch only when this failure is eligible for automatic fallback. */
    fun failed(token: Long, code: String): Long? {
        if (token != epoch || closed || phase !in setOf(Phase.PREPARING, Phase.PLAYING)) return null
        reason = code
        if (!started && index + 1 < count) return select(index + 1)
        phase = Phase.FAILED; return null
    }
    fun ended(token: Long): Long? {
        if (token != epoch || closed || phase !in setOf(Phase.PREPARING, Phase.PLAYING)) return null
        if (!started) return failed(token, "empty_resource")
        phase = Phase.COMPLETE; return null
    }
    fun pause(): Boolean {
        if (closed || phase !in setOf(Phase.PREPARING, Phase.PLAYING)) return false
        epoch++; phase = Phase.PAUSED; return true
    }
    /** User requested resume; retain whether playback had already succeeded before interruption. */
    fun resume(): Long? {
        if (closed || phase != Phase.PAUSED) return null
        epoch++; phase = if (started) Phase.PLAYING else Phase.PREPARING; return epoch
    }
    fun close() { closed = true; epoch++; phase = Phase.CLOSED }
}
