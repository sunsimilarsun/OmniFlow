package dev.omniflow.omniflow

/** Bounded incremental source display. Does not change stored rules or search. */
internal object SearchSourcePagePolicy {
    const val CHUNK_SIZE = 24
    const val MAX_SOURCES = 264 // max 200 rules + 64 user-picked shortcuts

    fun count(currentLimit: Int, total: Int): Int =
        minOf(total.coerceIn(0, MAX_SOURCES),
            currentLimit.coerceIn(CHUNK_SIZE, MAX_SOURCES))

    fun next(currentLimit: Int, total: Int): Int {
        val capped = currentLimit.coerceIn(0, MAX_SOURCES)
        val expanded = if (capped < CHUNK_SIZE) CHUNK_SIZE
            else minOf(MAX_SOURCES, capped + CHUNK_SIZE)
        return minOf(total.coerceIn(0, MAX_SOURCES), expanded)
    }
}
