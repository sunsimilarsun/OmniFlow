package dev.omniflow.media

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Reserve cleanup capacity before opening a transport: teardown never falls back to the UI thread. */
internal class MediaTrialIoCloser(private val limit: Int = 16, workers: Int = 2) {
    init { require(limit > 0 && workers in 1..limit) }
    private val slots = Semaphore(limit)
    private val executor = ThreadPoolExecutor(workers, workers, 10, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(limit),
        { task -> Thread(task, "media-trial-close").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }

    fun reserve(): Ticket {
        check(slots.tryAcquire()) { "Playback transport cleanup is busy" }
        return Ticket()
    }

    inner class Ticket internal constructor() {
        private val closing = AtomicBoolean()
        private val finished = CountDownLatch(1)
        val isClosing: Boolean get() = closing.get()

        fun close(action: () -> Unit) {
            if (!closing.compareAndSet(false, true)) return
            // At most `limit` reserved tickets can each submit once, so this queue cannot fill.
            executor.execute {
                try { action() }
                finally { slots.release(); finished.countDown() }
            }
        }

        internal fun await(timeout: Long, unit: TimeUnit) = finished.await(timeout, unit)
    }
}
