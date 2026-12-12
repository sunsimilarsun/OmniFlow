package dev.omniflow.omniflow

import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * A deadline-aware boundary around blocking platform DNS. There is no pending queue.
 * Cancellation cannot force every OS resolver to return: at most two daemon workers
 * may remain occupied; further lookups fail quickly until a worker becomes available.
 * Cancelled resolutions return addresses to nobody and cannot continue an HTTP request.
 */
internal class BrowserBoundedDns(
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
) : AutoCloseable {
    private val ids = AtomicInteger()
    private val workers = ThreadPoolExecutor(0, MAX_WORKERS, 30L, TimeUnit.SECONDS,
        SynchronousQueue<Runnable>(), { task ->
            Thread(task, "browser-media-dns-${ids.incrementAndGet()}").apply { isDaemon = true }
        }, ThreadPoolExecutor.AbortPolicy())

    fun lookup(hostname: String, deadlineNanos: Long): List<InetAddress> {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("DNS lookup cancelled")
        val remaining = deadlineNanos - System.nanoTime()
        if (remaining <= 0L) throw SocketTimeoutException("DNS deadline reached")
        val future = try { workers.submit<List<InetAddress>> { resolve(hostname) } }
            catch (_: RejectedExecutionException) { throw UnknownHostException("DNS lookup capacity reached") }
        try {
            val waitNanos = minOf(TimeUnit.MILLISECONDS.toNanos(MAX_LOOKUP_MS), deadlineNanos - System.nanoTime())
            if (waitNanos <= 0L) throw TimeoutException()
            val result = future.get(waitNanos, TimeUnit.NANOSECONDS)
            if (System.nanoTime() >= deadlineNanos) throw TimeoutException()
            if (result.isEmpty()) throw UnknownHostException("DNS returned no usable addresses")
            return result
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw SocketTimeoutException("DNS lookup timed out")
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw InterruptedIOException("DNS lookup cancelled")
        } catch (_: ExecutionException) {
            throw UnknownHostException("DNS lookup failed")
        }
    }

    override fun close() { workers.shutdownNow() }

    companion object {
        const val MAX_WORKERS = 2
        const val MAX_LOOKUP_MS = 2500L
        val shared: BrowserBoundedDns by lazy { BrowserBoundedDns() }
    }
}
