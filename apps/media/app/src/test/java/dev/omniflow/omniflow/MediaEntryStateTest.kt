package dev.omniflow.omniflow

import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaEntryStateTest {
    private fun draft() = MediaEntryState().apply {
        url = "https://media.invalid/listen?token=secret"; kind = "AUDIO"
        userAgent = "My Player/2"
    }

    @Test fun defaultUsesEngineContextAndOnlyExplicitUserAgentCreatesAnotherIdentity() {
        val state = draft()
        val original = state.chosen()
        assertTrue(original.headers().isEmpty())
        state.customUserAgent = true
        val custom = state.chosen()
        assertEquals("My Player/2", custom.headers()["User-Agent"])
        assertNotEquals(original.id, custom.id)
        state.customUserAgent = false
        assertEquals(original.id, state.chosen().id)
        assertEquals("My Player/2", state.userAgent)
        state.customUserAgent = true; state.userAgent = "injected\r\nAuthorization: bad"
        assertTrue(runCatching { state.chosen() }.isFailure)
    }

    @Test fun permissionRequestRestoresOriginalContextAndDuplicateResultsCannotSubmitTwice() {
        val state = draft().apply { customUserAgent = true }
        val pending = checkNotNull(state.request(state.chosen(), play = true, permission = true))
        val saved = Bundle().also(state::save)
        val restored = MediaEntryState.restore(saved)
        assertEquals(state.url, restored.url); assertEquals("AUDIO", restored.kind)
        assertEquals(state.userAgent, restored.userAgent); assertTrue(restored.customUserAgent)
        assertEquals(pending.item, restored.pending?.item)
        assertEquals(pending.token, restored.permissionReturned()?.token)
        assertNull(restored.permissionReturned())
        assertNotNull(restored.begin(pending.token))
        assertNull(restored.begin(pending.token))
        assertNull(restored.request(restored.chosen(), false, false))
    }

    @Test fun completedSubmissionIsConsumedOnceAndStaleCallbacksCannotChangeANewRequest() {
        val state = draft()
        val pending = checkNotNull(state.request(state.chosen(), false, false))
        state.begin(pending.token); state.submitted(pending.token)
        state.complete(pending.token, Result.success(MediaOfflineDownloads.AddResult.STARTED))
        state.complete(pending.token, Result.failure(IllegalStateException("late")))
        assertEquals(MediaOfflineDownloads.AddResult.STARTED, state.takeCompletion()?.second?.getOrThrow())
        assertNull(state.takeCompletion())
        val newer = checkNotNull(state.request(state.chosen(), false, false))
        state.complete(pending.token, Result.success(MediaOfflineDownloads.AddResult.STARTED))
        assertEquals(newer.token, state.pending?.token)
        assertEquals(MediaEntryState.Phase.READY, state.pending?.phase)
    }

    @Test fun cancelBeforeSubmissionPreservesDraftForExplicitRetryButProcessDeathDoesNotReplayAcceptedWork() {
        val state = draft()
        val pending = checkNotNull(state.request(state.chosen(), true, false))
        state.begin(pending.token)
        state.complete(pending.token, Result.failure(MediaTransferException("SELECTION_CANCELLED")))
        assertEquals(MediaEntryState.Phase.READY, state.pending?.phase)
        assertNull(state.takeCompletion())
        state.begin(pending.token); state.submitted(pending.token)
        val recreated = MediaEntryState.restore(Bundle().also(state::save))
        assertEquals(MediaEntryState.Phase.REVIEW, recreated.pending?.phase)
        assertNull(recreated.begin(pending.token)); assertNull(recreated.permissionReturned())
        assertEquals(state.url, recreated.url)
    }
}
