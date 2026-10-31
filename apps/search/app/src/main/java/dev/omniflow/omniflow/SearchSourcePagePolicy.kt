package dev.omniflow.omniflow

/** Bounded incremental rendering; catalog size is NOT saved-rule capacity. */
internal object SearchSourcePagePolicy {
    const val CHUNK_SIZE = 24
    const val MAX_SOURCES = 264 // max 200 saved rules + 64 picked shortcuts
    const val MAX_CATALOG_CANDIDATES = 400 // bounded discovery across all entry types

    fun count(currentLimit: Int, total: Int,
              maxEntries: Int = MAX_SOURCES): Int {
        val cap = maxEntries.coerceIn(CHUNK_SIZE, MAX_CATALOG_CANDIDATES)
        return minOf(total.coerceIn(0, cap),
            currentLimit.coerceIn(CHUNK_SIZE, cap))
    }

    fun next(currentLimit: Int, total: Int,
             maxEntries: Int = MAX_SOURCES): Int {
        val cap = maxEntries.coerceIn(CHUNK_SIZE, MAX_CATALOG_CANDIDATES)
        val current = currentLimit.coerceIn(0, cap)
        val expanded = if (current < CHUNK_SIZE) CHUNK_SIZE
            else minOf(cap, current + CHUNK_SIZE)
        return minOf(total.coerceIn(0, cap), expanded)
    }
}
