package dev.omniflow.omniflow

/**
 * B4.2b in-memory network-range overlap estimator.
 *
 * The caller MUST supply a SHA-256 opaque resource key. We never retain URLs,
 * headers, cookies, response bodies or user browsing histories.
 *
 * Each resource keeps up to 48 coalesced intervals per role; only the most
 * recent 96 resource hashes remain. Eviction means the number is a conservative
 * sample, NOT a provably complete count of duplicate traffic.
 */
object MediaRangeOverlapLedger {
    enum class Role { PLAYER, DOWNLOAD }
    private data class Span(val from: Long, val until: Long)
    private class History {
        val player = ArrayList<Span>()
        val download = ArrayList<Span>()
    }

    private const val MAX_RESOURCES = 96
    private const val MAX_INTERVALS_PER_ROLE = 48

    private val histories = object : LinkedHashMap<String, History>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, History>): Boolean =
            size > MAX_RESOURCES
    }

    /**
     * Returns bytes of this NEW network transfer overlapping bytes previously
     * observed by the OTHER role for the identical opaque resource key.
     * Repeated requests within one role do not count as cross-role duplication.
     */
    @Synchronized
    fun record(role: Role, opaqueResourceKey: String, start: Long, bytes: Long): Long {
        if (opaqueResourceKey.length != 64 ||
            opaqueResourceKey.any { it !in '0'..'9' && it !in 'a'..'f' } ||
            start < 0 || bytes <= 0 || start > Long.MAX_VALUE - bytes) return 0
        val end = start + bytes
        val history = histories.getOrPut(opaqueResourceKey) { History() }
        val mine = if (role == Role.PLAYER) history.player else history.download
        val other = if (role == Role.PLAYER) history.download else history.player
        var duplicate = 0L
        for (span in other) {
            val common = minOf(end, span.until) - maxOf(start, span.from)
            if (common > 0) duplicate += common // opposite list has no overlaps
        }
        insertCoalesced(mine, Span(start, end))
        return duplicate
    }

    private fun insertCoalesced(spans: MutableList<Span>, newest: Span) {
        var from = newest.from
        var until = newest.until
        val iterator = spans.iterator()
        while (iterator.hasNext()) {
            val old = iterator.next()
            if (old.until >= from && old.from <= until) {
                from = minOf(from, old.from)
                until = maxOf(until, old.until)
                iterator.remove()
            }
        }
        spans.add(Span(from, until))
        // Bounded-memory approximation: discard the oldest retained intervals.
        while (spans.size > MAX_INTERVALS_PER_ROLE) spans.removeAt(0)
    }

    /** Reset only anonymous volatile diagnostics; never touch media cache files. */
    @Synchronized fun reset() { histories.clear() }

    @Synchronized fun retainedResourceCount(): Int = histories.size
}
