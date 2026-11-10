package dev.omniflow.media

import android.os.Looper
import android.os.StrictMode
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaTrialCleanupTest {
    @Test fun mainThreadCloseCancelsActiveCallOnIoAndRejectsSubsequentRequests() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val accepted = CountDownLatch(1)
        val allowServerExit = CountDownLatch(1)
        val cancelled = AtomicReference<Thread>()
        val calls = AtomicInteger()
        val worker = Thread {
            try { server.accept().use { socket ->
                socket.soTimeout = 3000
                socket.getInputStream().read()
                accepted.countDown()
                allowServerExit.await(3, TimeUnit.SECONDS)
            } } catch (_: IOException) { }
        }.apply { isDaemon = true; start() }
        val origin = "http://127.0.0.1:${server.localPort}/"
        val base = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.set(Thread.currentThread()); calls.incrementAndGet() }
        }).build()
        val transport = MediaTrialHttp(origin, emptyMap(), base, publicTargetsOnly = false)
        val requestFinished = CountDownLatch(1)
        val requestThread = Thread {
            try { transport.client.newCall(Request.Builder().url(origin).build()).execute().close() }
            catch (_: IOException) { }
            finally { requestFinished.countDown() }
        }.apply { isDaemon = true; start() }
        try {
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            assertEquals(Looper.getMainLooper().thread, Thread.currentThread())
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyDeathOnNetwork().build())
                transport.close(); transport.close()
            } finally { StrictMode.setThreadPolicy(previousPolicy) }
            assertTrue(transport.awaitClosed(3, TimeUnit.SECONDS))
            assertTrue(requestFinished.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
            assertNotNull(cancelled.get())
            assertNotEquals(Looper.getMainLooper().thread, cancelled.get())
            assertTrue(transport.client.dispatcher.executorService.isShutdown)
            try {
                transport.client.newCall(Request.Builder().url(origin).build()).execute().close()
                fail("Closed session opened another request")
            } catch (error: IOException) { assertEquals("Playback session is closed", error.message) }
        } finally {
            transport.close(); allowServerExit.countDown(); server.close()
            worker.join(1000); requestThread.join(1000)
        }
    }

    @Test fun cleanupCapacityIsReservedAndCannotOverflowOrRunOnTheCaller() {
        val closer = MediaTrialIoCloser(limit = 3, workers = 1)
        val tickets = (1..3).map { closer.reserve() }
        try { closer.reserve(); fail("Unbounded transport admission") } catch (_: IllegalStateException) { }
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicInteger()
        val caller = Thread.currentThread()
        tickets.first().close { running.countDown(); release.await(3, TimeUnit.SECONDS); closed.incrementAndGet() }
        assertTrue(running.await(3, TimeUnit.SECONDS))
        tickets.drop(1).forEach { ticket -> ticket.close { assertNotEquals(caller, Thread.currentThread()); closed.incrementAndGet() } }
        tickets.forEach { it.close { fail("Same transport closed twice") } }
        assertEquals(0, closed.get())
        release.countDown()
        assertTrue(tickets.all { it.await(3, TimeUnit.SECONDS) })
        assertEquals(3, closed.get())
        val next = closer.reserve()
        next.close { assertNotEquals(caller, Thread.currentThread()) }
        assertTrue(next.await(3, TimeUnit.SECONDS))
    }
}
