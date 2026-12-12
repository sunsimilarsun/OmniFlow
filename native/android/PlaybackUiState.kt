package dev.omniflow.omniflow

/** Pure policies: no Android, player, network, or download initialization. */
internal enum class PlayerDisplayMode { NORMAL, LANDSCAPE, PORTRAIT, PIP_REQUESTED, PIP }

internal class PlayerModeState(initial: PlayerDisplayMode = PlayerDisplayMode.NORMAL) {
    var mode = if (initial == PlayerDisplayMode.PIP || initial == PlayerDisplayMode.PIP_REQUESTED)
        PlayerDisplayMode.NORMAL else initial
        private set
    var beforePip = mode
        private set
    fun fullScreen(portrait: Boolean) {
        if (mode != PlayerDisplayMode.PIP && mode != PlayerDisplayMode.PIP_REQUESTED)
            mode = if (portrait) PlayerDisplayMode.PORTRAIT else PlayerDisplayMode.LANDSCAPE
    }
    fun requestPip(): Boolean {
        if (mode == PlayerDisplayMode.PIP || mode == PlayerDisplayMode.PIP_REQUESTED) return false
        beforePip = mode; mode = PlayerDisplayMode.PIP_REQUESTED; return true
    }
    fun pipConfirmed() { if (mode != PlayerDisplayMode.PIP_REQUESTED && mode != PlayerDisplayMode.PIP) beforePip = mode; mode = PlayerDisplayMode.PIP }
    fun pipRejected() { if (mode == PlayerDisplayMode.PIP_REQUESTED) mode = beforePip }
    fun pipExited() { if (mode == PlayerDisplayMode.PIP || mode == PlayerDisplayMode.PIP_REQUESTED) mode = beforePip }
    fun back(): Boolean = when (mode) {
        PlayerDisplayMode.LANDSCAPE, PlayerDisplayMode.PORTRAIT -> { mode = PlayerDisplayMode.NORMAL; true }
        else -> false
    }
}

internal class PlaybackLifecycle(var wantsPlay: Boolean = true) {
    var visible = false
    var inPip = false
    var closed = false
    val mayPlay: Boolean get() = !closed && (visible || inPip) && wantsPlay
}

internal class PlaybackGeneration {
    private var revision = 0L
    private var closed = false
    fun next(): Long { check(!closed); return ++revision }
    fun accepts(value: Long) = !closed && value == revision
    fun close() { closed = true; revision++ }
}

internal object PlaybackMath {
    fun canSeek(duration: Long, seekable: Boolean) = seekable && duration > 0L
    fun seek(position: Long, delta: Long, duration: Long, seekable: Boolean): Long? {
        if (!canSeek(duration, seekable)) return null
        val p = position.coerceIn(0L, duration)
        return if (delta >= 0) p + minOf(delta, duration - p)
            else p - minOf(if (delta == Long.MIN_VALUE) Long.MAX_VALUE else -delta, p)
    }
    fun fromSlider(value: Int, duration: Long): Long? = if (duration <= 0) null else
        ((duration.toDouble() * value.coerceIn(0, 1000)) / 1000).toLong().coerceIn(0, duration)
    fun toSlider(position: Long, duration: Long): Int = if (duration <= 0) 0 else
        ((position.coerceIn(0, duration).toDouble() / duration) * 1000).toInt().coerceIn(0, 1000)
    fun speed(value: Float): Float = if (value.isFinite() && value in .25f..3f) value else 1f
    fun time(ms: Long): String {
        if (ms < 0) return "--:--"
        val seconds = ms / 1000
        return if (seconds >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)
            else "%02d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
    }
    /** Different URLs are NOT interchangeable representations without evidence. */
    fun switchPosition(oldUrl: String, nextUrl: String, position: Long): Long =
        if (oldUrl == nextUrl) position.coerceAtLeast(0) else 0
}

/**
 * Service-side seek policy for an explicit timepoint. The generation is a
 * selection epoch, not a periodic progress tick. Reject stale sessions and
 * non-seekable or in-flight sources without touching the Player.
 */
internal object MediaSeekPolicy {
    fun targetPosition(
        expectedSessionId: String?,
        expectedMediaRef: String?,
        expectedGeneration: Long,
        sessionId: String,
        mediaRef: String?,
        generation: Long,
        positionMs: Long,
        durationMs: Long,
        seekable: Boolean,
        preparing: Boolean,
    ): Long? {
        if (expectedSessionId.isNullOrBlank() ||
            expectedMediaRef.isNullOrBlank() ||
            expectedSessionId != sessionId ||
            expectedMediaRef != mediaRef ||
            expectedGeneration <= 0L ||
            expectedGeneration != generation ||
            positionMs < 0L ||
            preparing ||
            !PlaybackMath.canSeek(durationMs, seekable)
        ) return null
        return positionMs.coerceAtMost(durationMs)
    }
}

internal data class PlayerUiSnapshot(
    val preparing: Boolean = false, val buffering: Boolean = false,
    val playing: Boolean = false, val wantsPlay: Boolean = true,
    val ended: Boolean = false, val positionMs: Long = 0,
    val durationMs: Long = -1, val seekable: Boolean = false,
    val speed: Float = 1f, val message: String = "准备播放…", val error: String = "",
    val cacheLabel: String = "", val videoWidth: Int = 0, val videoHeight: Int = 0,
    val mediaTitle: String = "",
    val queuePosition: Int = -1, val queueCount: Int = 0,
    val canPrevious: Boolean = false, val canNext: Boolean = false,
    val repeatMode: AudioRepeatMode = AudioRepeatMode.ORDER,
    val sleepDeadlineElapsed: Long = 0L, val stopAtEnd: Boolean = false,
    /** Playback buffer, never the persistent download progress. */
    val bufferedPositionMs: Long = 0L,
)

/** Queue decisions contain only resource IDs. They never infer cache equivalence or download identity. */
internal enum class AudioRepeatMode { ORDER, ALL, ONE }

internal class AudioQueueState {
    private var ids: List<String> = emptyList()
    var currentId: String? = null
        private set
    var repeatMode: AudioRepeatMode = AudioRepeatMode.ORDER
        private set
    val count: Int get() = ids.size
    val position: Int get() = ids.indexOf(currentId)
    fun replace(values: List<String>, selected: String) {
        val unique = values.filter { it.isNotBlank() }.distinct().take(40)
        ids = if (selected.isBlank() || selected in unique) unique else unique.take(39) + selected
        currentId = selected.takeIf { it in ids } ?: ids.firstOrNull()
    }
    fun select(id: String): Boolean {
        if (id !in ids) return false
        currentId = id
        return true
    }
    fun cycleRepeat(): AudioRepeatMode {
        repeatMode = when (repeatMode) {
            AudioRepeatMode.ORDER -> AudioRepeatMode.ALL
            AudioRepeatMode.ALL -> AudioRepeatMode.ONE
            AudioRepeatMode.ONE -> AudioRepeatMode.ORDER
        }
        return repeatMode
    }
    /** null means the boundary was reached; manual previous ignores single-item repeat. */
    fun target(delta: Int, automatic: Boolean = false): String? {
        val index = position
        if (index < 0 || ids.isEmpty()) return null
        if (automatic && repeatMode == AudioRepeatMode.ONE) return ids[index]
        val next = index + delta
        if (next in ids.indices) return ids[next]
        return if (repeatMode == AudioRepeatMode.ALL) ids[((next % ids.size) + ids.size) % ids.size] else null
    }
    fun canPrevious() = target(-1) != null
    fun canNext() = target(1) != null
}
