package dev.omniflow.omniflow

import android.os.Handler
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.Calendar
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
internal class HomeFocusBoundaryTimerTest {
    private fun beforeMidnight() = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test fun foregroundReminderBoundaryFiresOnceAndStopCancelsNextMidnightCallback() {
        var now = beforeMidnight()
        var calls = 0
        val timer = HomeFocusBoundaryTimer(Handler(Looper.getMainLooper()), { now }) { calls++ }
        val summary = HomeFocusSummary(now, HomeTodoSummary("ready", 1, 0, listOf("今日")),
            HomeReminderSummary("ready", UUID.randomUUID().toString(), "即将提醒", now + 30_000L), emptyList())
        timer.arm(summary)
        assertEquals(now + 30_000L, timer.scheduledAt)
        now += 30_000L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals(1, calls)
        assertNull(timer.scheduledAt)
        timer.arm(summary)
        assertEquals(now + 30_000L, timer.scheduledAt)
        timer.cancel()
        now += 30_000L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
        assertEquals(1, calls)
        assertTrue(summary.isTodoStaleAt(now))
    }

    @Test fun staticForegroundCrossingMidnightInvokesRefreshWithoutPolling() {
        var now = beforeMidnight()
        var calls = 0
        val timer = HomeFocusBoundaryTimer(Handler(Looper.getMainLooper()), { now }) { calls++ }
        timer.arm(null)
        assertEquals(now + 60_000L, timer.scheduledAt)
        now += 60_000L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        assertEquals(1, calls)
        assertNull(timer.scheduledAt)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(2))
        assertEquals(1, calls)
    }
}
