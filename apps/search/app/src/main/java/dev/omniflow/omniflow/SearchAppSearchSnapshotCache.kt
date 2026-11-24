package dev.omniflow.omniflow

/** One in-process public-metadata snapshot. Waiting callers remain independently cancellable. */
internal class SearchAppSearchSnapshotCache<T>(
    private val ttlMs: Long = 60_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private data class Value<T>(val identity: String, val generation: Long, val loadedAt: Long, val data: T)
    private class Flight(val identity: String, val generation: Long)
    private val lock = Object()
    private var generation = 0L
    private var value: Value<T>? = null
    private var flight: Flight? = null

    fun invalidate() = synchronized(lock) {
        generation++
        value = null
        // A Binder call may still finish. Its old ticket can neither publish nor clear a new flight.
        flight = null
        lock.notifyAll()
    }

    fun get(identity: String, checkCancelled: () -> Unit, read: () -> T): T {
        while (true) {
            checkCancelled()
            val ticket = synchronized(lock) {
                checkCancelled()
                val now = clock()
                value?.takeIf { it.identity == identity && it.generation == generation &&
                    now - it.loadedAt in 0 until ttlMs }?.let { return it.data }
                if (flight == null) Flight(identity, generation).also { flight = it }
                else {
                    try { lock.wait(25L) } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        checkCancelled()
                        throw interrupted
                    }
                    null
                }
            } ?: continue
            try {
                val result = read()
                checkCancelled()
                synchronized(lock) {
                    checkCancelled()
                    if (flight === ticket && generation == ticket.generation) {
                        value = Value(identity, generation, clock(), result)
                        flight = null
                        lock.notifyAll()
                        return result
                    }
                    // Invalidation won the race. Discard the old result and join the current generation.
                }
            } catch (error: Throwable) {
                synchronized(lock) {
                    if (flight === ticket) flight = null
                    lock.notifyAll()
                }
                throw error
            }
        }
    }
}
