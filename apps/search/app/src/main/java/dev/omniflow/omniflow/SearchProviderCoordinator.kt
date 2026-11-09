package dev.omniflow.omniflow

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Independent, bounded lanes: an uncooperative Provider can occupy only its own lane.
 * Deadlines include queue time. Late completions, cancelled generations and expired values
 * never enter a snapshot. No replacement threads or persistent data are created.
 */
internal class SearchProviderCoordinator<T : Any>(keys: Set<String>) : AutoCloseable {
    enum class State { PENDING, READY, FAILED, TIMEOUT }
    data class Work<T>(val key: String, val budgetMs: Long, val cancel: () -> Unit, val read: () -> T)
    data class Snapshot<T>(val revision: Long, val values: Map<String, T>, val states: Map<String, State>)
    private class Running<T>(val work: Work<T>) {
        var future: Future<*>? = null
        var deadline: ScheduledFuture<*>? = null
        var state = State.PENDING
        var value: T? = null
    }
    private val workers = keys.associateWith { key ->
        ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(1),
            { task -> Thread(task, "search-provider-$key").apply { isDaemon = true } })
            .apply { allowCoreThreadTimeOut(true) }
    }
    // CancellationSignal can synchronously call a remote ContentProvider. Isolate that call
    // from both the UI and the deadline clock. Each lane has one running + one latest cancel;
    // an uncooperative remote cannot cause unbounded cancellation threads or queue growth.
    private val cancellers = keys.associateWith { key ->
        ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(1),
            { task -> Thread(task, "search-cancel-$key").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
    }
    private val clock = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "search-provider-deadlines").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var generation = 0L
    private var revision = 0L
    private var closed = false
    private var running = emptyMap<String, Running<T>>()

    fun submit(work: List<Work<T>>, changed: (Snapshot<T>) -> Unit) {
        require(work.map { it.key }.distinct().size == work.size)
        require(work.all { it.key in workers && it.budgetMs > 0 })
        cancel()
        synchronized(this) {
            if (closed) return
            val token = generation
            revision = 0L
            running = work.associate { it.key to Running(it) }
            for ((key, item) in running) {
                item.deadline = clock.schedule({
                    finish(token, key, State.TIMEOUT, null, changed)
                    item.future?.cancel(true)
                    cancelRemote(item)
                    workers.getValue(key).purge()
                }, item.work.budgetMs, TimeUnit.MILLISECONDS)
                try {
                    item.future = workers.getValue(key).submit {
                        val result = runCatching(item.work.read)
                        finish(token, key, if (result.isSuccess) State.READY else State.FAILED,
                            result.getOrNull(), changed)
                    }
                } catch (_: RejectedExecutionException) {
                    // A lane remains bounded even when an old Binder call ignores cancellation.
                    finish(token, key, State.FAILED, null, changed)
                }
            }
        }
    }

    private fun finish(token: Long, key: String, state: State, value: T?, changed: (Snapshot<T>) -> Unit) {
        val snapshot = synchronized(this) {
            val item = running[key]
            if (closed || token != generation || item == null || item.state != State.PENDING) return
            item.state = state; item.value = value; item.deadline?.cancel(false)
            Snapshot(++revision, running.mapNotNull { (name, result) ->
                result.value?.let { name to it }
            }.toMap(), running.mapValues { it.value.state })
        }
        changed(snapshot)
    }

    fun cancel() {
        val previous = synchronized(this) {
            generation++
            running.values.toList().also { running = emptyMap() }
        }
        previous.forEach { item ->
            item.deadline?.cancel(false)
            if (item.state == State.PENDING) {
                item.future?.cancel(true)
                cancelRemote(item)
            }
        }
        workers.values.forEach { it.purge() }
    }

    private fun cancelRemote(item: Running<T>) {
        runCatching { cancellers.getValue(item.work.key).execute { runCatching(item.work.cancel) } }
    }

    override fun close() {
        synchronized(this) { closed = true }
        cancel()
        clock.shutdownNow(); workers.values.forEach { it.shutdownNow() }
        cancellers.values.forEach { it.shutdown() }
    }
}
