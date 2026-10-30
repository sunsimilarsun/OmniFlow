package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaCapabilityRouterTest {
    private val request = MediaCapabilityProtocolV1.Request(1, "request-1", "media.library",
        "key-1", mapOf("action" to "open"))
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun success() = MediaCapabilityProtocolV1.Receipt(request.requestId, request.capabilityId,
        request.idempotencyKey, "OK", MediaCapabilityProtocolV1.Outcome.COMPLETED)
    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue("Timed out waiting for main-thread receipt", done())
    }

    @Test fun verificationRunsOffMainAndDuplicateRepliesDeliverOnceOnMain() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replies = mutableListOf<MediaCapabilityProtocolV1.Receipt>()
        val executed = AtomicInteger()
        try {
            MediaCapabilityRouter.dispatchValidated(context, request, {
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                replies.add(it)
            }) {
                assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                MediaCapabilityRouter.PortResolution(object : MediaCapabilityPort {
                    override fun execute(context: Context, request: MediaCapabilityProtocolV1.Request,
                        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit) {
                        assertEquals(Looper.getMainLooper(), Looper.myLooper())
                        executed.incrementAndGet()
                        callback(success())
                        callback(success())
                        throw IllegalStateException("after successful mutation")
                    }
                }) { null }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(replies.isEmpty())
            release.countDown()
            pumpUntil { replies.isNotEmpty() }
            assertEquals(1, executed.get())
            assertEquals(1, replies.size)
            assertEquals("OK", replies.single().code)
        } finally { release.countDown() }
    }

    @Test fun disableOrRegistrationChangeBeforeDispatchNeverExecutesThePort() {
        for (refusal in listOf("MODULE_DISABLED", "MODULE_CHANGED")) {
            val replies = mutableListOf<MediaCapabilityProtocolV1.Receipt>()
            val executed = AtomicInteger()
            MediaCapabilityRouter.dispatchValidated(context, request, { replies.add(it) }) {
                MediaCapabilityRouter.PortResolution(object : MediaCapabilityPort {
                    override fun execute(context: Context, request: MediaCapabilityProtocolV1.Request,
                        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit) { executed.incrementAndGet() }
                }) { refusal }
            }
            pumpUntil { replies.isNotEmpty() }
            assertEquals(0, executed.get())
            assertEquals(refusal, replies.single().code)
            assertEquals(MediaCapabilityProtocolV1.Outcome.REJECTED, replies.single().outcome)
        }
    }

    @Test fun timeoutDuringValidationCannotStartALateMutation() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resolved = CountDownLatch(1)
        val executed = AtomicInteger()
        val replies = mutableListOf<MediaCapabilityProtocolV1.Receipt>()
        try {
            MediaCapabilityRouter.dispatchValidated(context, request, { replies.add(it) }) {
                started.countDown()
                // Model a provider that finishes even after its I/O was interrupted.
                while (release.count != 0L) try { release.await() } catch (_: InterruptedException) { }
                resolved.countDown()
                MediaCapabilityRouter.PortResolution(object : MediaCapabilityPort {
                    override fun execute(context: Context, request: MediaCapabilityProtocolV1.Request,
                        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit) { executed.incrementAndGet() }
                }) { null }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
            assertEquals("STATUS_UNKNOWN", replies.single().code)
            release.countDown()
            assertTrue(resolved.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, executed.get())
            assertEquals(1, replies.size)
        } finally { release.countDown() }
    }

    @Test fun missingOrUnverifiedProviderIsARejectionBeforeDispatch() {
        for (code in listOf("MODULE_NOT_INSTALLED", "MODULE_VERIFICATION_FAILED", "MODULE_CAPABILITY_UNAVAILABLE")) {
            val replies = mutableListOf<MediaCapabilityProtocolV1.Receipt>()
            MediaCapabilityRouter.dispatchValidated(context, request, { replies.add(it) }) {
                throw ModulePortFailure(code)
            }
            pumpUntil { replies.isNotEmpty() }
            assertEquals(code, replies.single().code)
            assertEquals(MediaCapabilityProtocolV1.Outcome.REJECTED, replies.single().outcome)
        }
    }

    @Test fun providerExceptionAfterDispatchRemainsUnknownAndIsNotRetried() {
        val replies = mutableListOf<MediaCapabilityProtocolV1.Receipt>()
        val executed = AtomicInteger()
        MediaCapabilityRouter.dispatchValidated(context, request, { replies.add(it) }) {
            MediaCapabilityRouter.PortResolution(object : MediaCapabilityPort {
                override fun execute(context: Context, request: MediaCapabilityProtocolV1.Request,
                    callback: (MediaCapabilityProtocolV1.Receipt) -> Unit) {
                    executed.incrementAndGet()
                    throw IllegalStateException("possible write already happened")
                }
            }) { null }
        }
        pumpUntil { replies.isNotEmpty() }
        assertEquals(1, executed.get())
        assertEquals("STATUS_UNKNOWN", replies.single().code)
        assertEquals(MediaCapabilityProtocolV1.Outcome.UNKNOWN, replies.single().outcome)
    }
}
