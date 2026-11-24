package dev.omniflow.omniflow

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchRootAuthorizationSessionTest {
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(5)
        }
        fail(note)
    }

    @Test fun managerPauseAndConfigurationReattachmentKeepExactlyOneExplicitVerification() {
        val starts = AtomicInteger()
        val release = CountDownLatch(1)
        val session = SearchRootAuthorizationSession({
            starts.incrementAndGet(); release.await(); SearchRootProbe.Outcome(SearchRootProbe.Status.GRANTED, 25)
        }, initial = null, remember = {})
        val observations = mutableListOf<SearchRootAuthorizationSession.State>()
        try {
            session.attach { observations += it }
            assertEquals(0, starts.get())
            session.start(); await("explicit verification started") { starts.get() == 1 }
            session.detach() // Manager's system window pauses the screen.
            session.attach { observations += it } // The retained session is attached to the recreated screen.
            assertTrue(observations.last().running)
            session.start(); assertEquals(1, starts.get())
            session.detach(); release.countDown()
            await("result retained while no screen is attached") { session.state.last != null }
            session.attach { observations += it }
            assertEquals(SearchRootProbe.Status.GRANTED, observations.last().last?.outcome?.status)
            assertFalse(observations.last().running)
            assertEquals(1, starts.get())
        } finally { release.countDown(); session.close() }
    }

    @Test fun reopeningShowsRecentEvidenceWithoutExecutingSuAndOnlyExplicitRecheckUpdatesIt() {
        val previous = SearchRootAuthorizationSession.Check(SearchRootProbe.Outcome(SearchRootProbe.Status.GRANTED, 10), 1234)
        val starts = AtomicInteger()
        val session = SearchRootAuthorizationSession({
            starts.incrementAndGet(); SearchRootProbe.Outcome(SearchRootProbe.Status.NOT_GRANTED, 1)
        }, initial = previous, remember = {})
        try {
            session.attach { }
            assertSame(previous, session.state.last)
            assertEquals(0, starts.get())
            session.start()
            await("explicit check replaces stale grant with actual denial") {
                session.state.last?.outcome?.status == SearchRootProbe.Status.NOT_GRANTED
            }
            assertEquals(1, starts.get())
        } finally { session.close() }
    }
}
