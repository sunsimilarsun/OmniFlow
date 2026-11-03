package dev.omniflow.omniflow

/**
 * UI-thread-only bounded binding. The first small batch is immediate, remaining
 * batches use the host's next-frame callback. Cancellation discards stale work.
 * No permanent loop, worker, AndroidX dependency, result truncation or fake rows.
 */
internal class SearchFrameBatcher(
    private val postFrame: (Runnable) -> Unit,
    private val removeFrame: (Runnable) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime
) {
    private var generation = 0L
    private var pending: Runnable? = null

    fun cancel() {
        generation++
        pending?.let(removeFrame)
        pending = null
    }

    fun <T> submit(items: List<T>, bind: (T) -> Unit, complete: () -> Unit = {}) {
        cancel()
        val epoch = generation
        var index = 0
        val task = object : Runnable {
            override fun run() {
                if (epoch != generation) return
                pending = null
                val start = nowNanos()
                var bound = 0
                while (index < items.size && epoch == generation) {
                    bind(items[index++])
                    bound++
                    // One slow bind cannot be interrupted; never start another over budget.
                    if (bound >= SearchPerformancePolicy.MAX_BINDS_PER_FRAME ||
                        nowNanos() - start >= SearchPerformancePolicy.BIND_BUDGET_NS) break
                }
                if (epoch != generation) return
                if (index == items.size) complete()
                else { pending = this; postFrame(this) }
            }
        }
        task.run()
    }
}
