package dev.omniflow.omniflow

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bounded worker for revalidating user-selected targets; no Core host. */
internal object SearchAsyncWorker {
    private val pool = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(8), { task ->
            Thread(task, "omniflow-search-action").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }

    fun submit(action: () -> Unit): Future<*>? =
        try { pool.submit(action) } catch (_: RejectedExecutionException) { null }
}
