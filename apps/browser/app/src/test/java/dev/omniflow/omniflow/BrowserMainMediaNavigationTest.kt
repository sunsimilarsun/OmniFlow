package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMainMediaNavigationTest {
    private val page = "https://page.example/watch"
    private val audio = "https://audio.example/song.m4a"
    private fun request(epoch: Long, method: String = "GET", url: String = audio) =
        BrowserMediaFrameSources.Observation(url, method, headers = mapOf("Referer" to page,
            "Cookie" to "never-retain", "Authorization" to "never-retain"), contextIdentity = "observed", generation = epoch, isMainFrame = true)

    @Test fun pagePreviewWaitsForActualPlayerForTheWholeCurrentDocument() {
        var now = 100L
        val state = BrowserMainMediaNavigation { now }
        state.reset(page, 1)
        state.expectPreview(audio)
        state.observe(request(1), page)
        state.reset(audio, 2, true)
        now += BrowserMainMediaNavigation.TTL_MS * 2
        assertTrue(state.awaitingPreviewPlayer(audio, 2))
        assertNull(state.confirmPreviewPlayer("https://audio.example/other.m4a", 2))
        assertNull(state.confirmPreviewPlayer(audio, 1))
        assertTrue(state.awaitingPreviewPlayer(audio, 2))
        assertEquals(page, state.confirmPreviewPlayer(audio, 2)!!.sourceDocumentUrl)
        assertFalse(state.awaitingPreviewPlayer(audio, 2))
    }

    @Test fun previewConfirmationCannotReviveNonGetOrLeakAcrossNavigation() {
        val state = BrowserMainMediaNavigation()
        state.reset(page, 1); state.expectPreview(audio); state.observe(request(1), page)
        state.reset(audio, 2, true)
        state.observe(request(2, "POST"), page)
        assertNull(state.confirmPreviewPlayer(audio, 2))
        assertTrue(state.awaitingPreviewPlayer(audio, 2))
        assertNull(state.source(audio, "observed", 2))
        state.reset(page, 3)
        state.expectPreview(audio)
        state.reset("https://audio.example/other.m4a", 4, true)
        assertFalse(state.awaitingPreviewPlayer(audio, 4))
        assertFalse(state.awaitingPreviewPlayer("https://audio.example/other.m4a", 4))
    }

    @Test fun previewExpectationNeverInventsARequestAndExpiresBeforeNavigation() {
        var now = 100L
        val state = BrowserMainMediaNavigation { now }
        state.reset(page, 1); state.expectPreview(audio)
        state.reset(audio, 2, true)
        assertNull(state.confirmPreviewPlayer(audio, 2))
        assertNull(state.observed(audio, 2))
        state.expectPreview(audio)
        now += BrowserMainMediaNavigation.TTL_MS
        state.reset(audio, 3, true)
        assertFalse(state.awaitingPreviewPlayer(audio, 3))
    }

    @Test fun aPendingActualGetSurvivesOnlyTheImmediatelyMatchingNavigation() {
        val state = BrowserMainMediaNavigation()
        state.reset(page, 1)
        assertNull(state.observe(request(1), page))
        val adopted = state.reset(audio, 2, true)!!
        assertEquals(page, adopted.sourceDocumentUrl)
        assertEquals(mapOf("Referer" to page), adopted.observation.headers)
        assertEquals(page, state.source(audio, "observed", 2))
        assertNull(state.reset(audio, 3, true))
        assertNull(state.source(audio, "observed", 3))
        assertNull(state.observe(request(1), page))
    }

    @Test fun aDifferentNavigationAndOrdinaryResetDiscardPendingEvidence() {
        val state = BrowserMainMediaNavigation()
        state.reset(page, 1)
        state.observe(request(1), page)
        assertNull(state.reset("https://page.example/other", 2, true))
        assertNull(state.reset(audio, 3, true))
        state.observe(request(3), page)
        assertNull(state.reset(audio, 4))
    }

    @Test fun pendingAndLateIoCallbacksExpireAndClockRollbackIsRejected() {
        var now = 100L
        val state = BrowserMainMediaNavigation { now }
        state.reset(page, 1); state.observe(request(1), page)
        now += BrowserMainMediaNavigation.TTL_MS
        assertNull(state.reset(audio, 2, true))
        now += BrowserMainMediaNavigation.TTL_MS
        assertNull(state.observe(request(1), page))
        state.reset(page, 3); state.observe(request(3), page)
        now--
        assertNull(state.reset(audio, 4, true))
    }

    @Test fun negativeMethodsReplacePendingGetAndNeverCreateAPlaybackBinding() {
        val state = BrowserMainMediaNavigation()
        state.reset(page, 1); state.observe(request(1), page)
        state.observe(request(1, "POST"), page)
        assertNull(state.reset(audio, 2, true))
        assertTrue(state.knownNonGet(audio, 2))
        assertNull(state.source(audio, "observed", 2))
    }

    @Test fun unicodeAndAsciiMatchOnlyTheSameMediaDocumentWithoutDecodingSignedQueries() {
        val state = BrowserMainMediaNavigation()
        val raw = "https://audio.example/Top排行榜/周报1.m4a?sig=x%2By&path=%2Fkeep"
        val encoded = java.net.URI(raw).toASCIIString()
        state.reset(page, 1); state.observe(request(1, url = encoded), page)
        val adopted = state.reset(raw, 2, true)!!
        assertEquals(encoded, adopted.observation.url)
        assertEquals(raw, state.currentDocument(encoded, 2))
        assertFalse(BrowserMainMediaNavigation.sameUrl(encoded, encoded.replace("%2F", "/")))
        assertFalse(BrowserMainMediaNavigation.sameUrl(encoded, encoded.replace("x%2By", "x+y")))
    }

    @Test fun aLatePostRevokesTheExactGetInItsAdoptedEpochInsteadOfTheOldSnapshotEpoch() {
        val state = BrowserMainMediaNavigation()
        state.reset(page, 1); state.observe(request(1), page)
        state.reset(audio, 2, true)
        val update = state.observeChange(request(1, "POST"), page)!!
        assertEquals(2L, update.generation)
        assertEquals(2L, update.revoked!!.observation.generation)
        assertTrue(update.matchesCurrent)
        assertNull(update.resolved)
        assertNull(state.source(audio, "observed", 2))
        assertTrue(state.knownNonGet(audio, 2))
    }
}
