package dev.omniflow.omniflow

/** Small, deterministic tuning policy. Values are budgets, not measured performance claims. */
internal object SearchPerformancePolicy {
    // Heavy source work only; the immutable in-memory first batch runs immediately.
    const val INPUT_COALESCE_MS = 48L
    const val INPUT_IDLE_MS = 180L
    const val MAX_BINDS_PER_FRAME = 4
    const val BIND_BUDGET_NS = 1_500_000L
    // Per optional Provider, including queued time. A deadline is a partial-result boundary,
    // never evidence that the Provider contains no matches or that Binder has stopped running.
    const val PROVIDER_BUDGET_MS = 1200L
    const val APP_SEARCH_BUDGET_MS = 1200L
    // Optional phonetic enrichment never holds the initial name/package results.
    const val LOCAL_ENRICHMENT_BUDGET_MS = 2500L

    fun queryDelayMs(previousAtMs: Long?, nowMs: Long): Long = when {
        previousAtMs == null || nowMs < previousAtMs -> 0L
        nowMs - previousAtMs >= INPUT_IDLE_MS -> 0L
        else -> INPUT_COALESCE_MS
    }
}
