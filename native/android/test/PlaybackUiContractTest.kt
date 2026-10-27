package dev.omniflow.omniflow
import org.junit.Test
import org.junit.Assert.assertEquals
class PlaybackUiContractTest {
    @Test fun policyMatrix() { assertEquals(62, PlaybackUiContractChecks.run()) }
}

/** Real queue ordering, repeat boundaries and invalid-resource cases; SDK independent. */
class AudioQueueStateTest {
    @Test fun preservesSourceOrderingWhenSelectingAnotherTrack() {
        val queue = AudioQueueState()
        queue.replace(listOf("a", "b", "c"), "a")
        assertEquals("b", queue.target(1))
        assertEquals(true, queue.select("b"))
        queue.replace(listOf("a", "b", "c"), "b")
        assertEquals(1, queue.position)
        assertEquals("a", queue.target(-1))
        assertEquals("c", queue.target(1))
    }
    @Test fun singleItemHasNoNextOrPreviousInOrderMode() {
        val queue = AudioQueueState()
        queue.replace(emptyList(), "only")
        assertEquals(1, queue.count)
        assertEquals(null, queue.target(1))
        assertEquals(null, queue.target(-1))
    }
    @Test fun neverSelectUnknownOrDuplicateIds() {
        val queue = AudioQueueState()
        queue.replace(listOf("a", "a", "", "b"), "a")
        assertEquals(2, queue.count)
        assertEquals(false, queue.select("unknown"))
        assertEquals(0, queue.position)
    }
    @Test fun repeatAllWrapsBothDirections() {
        val queue = AudioQueueState()
        queue.replace(listOf("a", "b"), "a")
        assertEquals(AudioRepeatMode.ALL, queue.cycleRepeat())
        assertEquals("b", queue.target(-1))
        queue.select("b")
        assertEquals("a", queue.target(1, automatic = true))
    }
    @Test fun repeatOneAffectsAutoEndButNotManualNext() {
        val queue = AudioQueueState()
        queue.replace(listOf("a", "b"), "a")
        queue.cycleRepeat();queue.cycleRepeat()
        assertEquals(AudioRepeatMode.ONE, queue.repeatMode)
        assertEquals("a", queue.target(1, automatic = true))
        assertEquals("b", queue.target(1, automatic = false))
    }
    @Test fun repeatCycleRestoresBoundaryStopping() {
        val queue = AudioQueueState()
        queue.replace(listOf("a", "b"), "b")
        queue.cycleRepeat();queue.cycleRepeat()
        assertEquals(AudioRepeatMode.ORDER, queue.cycleRepeat())
        assertEquals(null, queue.target(1, automatic = true))
    }
    @Test fun currentAlwaysIncludedWithoutBreakingBound() {
        val queue = AudioQueueState()
        queue.replace((0..50).map { "track" + it }, "last")
        assertEquals(40, queue.count)
        assertEquals("last", queue.currentId)
        assertEquals(39, queue.position)
    }
}
