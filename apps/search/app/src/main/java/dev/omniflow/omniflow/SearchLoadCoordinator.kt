package dev.omniflow.omniflow

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One running and one queued load, latest wins. IO remains subject to its own interruption support. */
internal class SearchLoadCoordinator(name: String) {
    private val worker = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { task -> Thread(task, name).apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }
    private var active: Future<*>? = null
    private var generation = 0L
    private var closed = false

    @Synchronized fun submit(task: (isCurrent: () -> Boolean) -> Unit): Boolean {
        if (closed) return false
        cancel()
        val token = generation
        return try {
            active = worker.submit {
                val current = { synchronized(this) { !closed && token == generation } && !Thread.currentThread().isInterrupted }
                if (current()) task(current)
            }
            true
        } catch (_: RejectedExecutionException) { false }
    }
    @Synchronized fun cancel() {
        generation++
        active?.cancel(true); active = null
        worker.purge()
    }
    @Synchronized fun close() { closed = true; cancel(); worker.shutdownNow() }
}
