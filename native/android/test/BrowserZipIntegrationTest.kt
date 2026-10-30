package dev.omniflow.omniflow

import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Exercises the SAME browser screen shipped in ZIP, with Android simulated by Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33], manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserZipIntegrationTest {
    private fun web(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) web(view.getChildAt(i))?.let { return it }
        return null
    }
    @Test fun realBrowserScreenNavigatesAndRestoresUrlAfterRecreation() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent().putExtra(FeatureEntryPoints.BROWSER_URL,"https://example.org/zip-test")).setup()
        try {
            val browser = web(controller.get().window.decorView)
            assertNotNull(browser)
            assertEquals("https://example.org/zip-test",shadowOf(browser!!).lastLoadedUrl)
            controller.recreate()
            val restored = web(controller.get().window.decorView)
            assertNotNull(restored)
            assertEquals("https://example.org/zip-test",shadowOf(restored!!).lastLoadedUrl)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun core13MediaRequestsAreValidatedAndNeverCarryCookies() {
        val headers = mapOf(
            "Cookie" to "sid=secret",
            "Authorization" to "Bearer secret",
            "Referer" to "https://example.org/",
            "User-Agent" to "OmniFlowWebView"
        )
        val url = "https://cdn.example.org/film.m3u8?token=private"
        val play = BrowserMediaHandoff.playRequest(url, "HLS", "电影", headers)
        assertEquals(MediaCapabilityProtocolV1.Capability.PLAY, play.capabilityId)
        assertNull(MediaCapabilityProtocolV1.validateRequest(play))
        assertEquals("https://example.org/", play.arguments["refererOrigin"])
        assertEquals("OmniFlowWebView", play.arguments["userAgent"])
        assertFalse(play.arguments.containsKey("Cookie"))
        assertFalse(play.arguments.containsKey("Authorization"))
        assertFalse(play.arguments.containsKey("safeReferer"))
        val lookup = BrowserMediaHandoff.savedCandidatesRequest(url, "HLS")
        assertEquals(MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES, lookup.capabilityId)
        assertNull(lookup.idempotencyKey)
        assertNull(MediaCapabilityProtocolV1.validateRequest(lookup))
        val download = BrowserMediaHandoff.downloadRequest(url, "HLS", "电影", headers, "session-A")
        val duplicate = BrowserMediaHandoff.downloadRequest(url, "HLS", "电影", headers, "session-A")
        assertEquals(MediaCapabilityProtocolV1.Capability.DOWNLOAD, download.capabilityId)
        assertEquals("start", download.arguments["action"])
        assertEquals(true, download.arguments["confirmed"])
        assertNull(MediaCapabilityProtocolV1.validateRequest(download))
        assertEquals(download.idempotencyKey, duplicate.idempotencyKey)
        assertNotEquals(download.requestId, duplicate.requestId)
        assertNotEquals(download.idempotencyKey,
            BrowserMediaHandoff.downloadRequest(url, "HLS", "电影", headers, "session-B").idempotencyKey)
        assertNull(MediaCapabilityProtocolV1.validateRequest(BrowserMediaHandoff.libraryRequest()))
    }

    @Test fun mediaReceiptClassificationDoesNotInventCompletedDownloads() {
        val request = BrowserMediaHandoff.savedCandidatesRequest(
            "https://cdn.example.org/file.mp4", "VIDEO"
        )
        fun receipt(cache: String, state: String) = MediaCapabilityProtocolV1.Receipt(
            request.requestId, request.capabilityId, null,
            MediaCapabilityProtocolV1.Code.OK,
            MediaCapabilityProtocolV1.Outcome.COMPLETED,
            data = mapOf("matches" to listOf(
                mapOf("taskId" to "task-1", "matchType" to "exact",
                    "taskState" to state, "cacheEvidence" to cache)
            ))
        )
        assertFalse(BrowserMediaHandoff.hasVerifiedSavedCopy(receipt("partial", "completed")))
        assertFalse(BrowserMediaHandoff.hasVerifiedSavedCopy(receipt("complete", "running")))
        assertTrue(BrowserMediaHandoff.hasExistingTask(receipt("partial", "running")))
        assertTrue(BrowserMediaHandoff.hasVerifiedSavedCopy(receipt("complete", "completed")))
        assertTrue(BrowserMediaHandoff.isUnavailable(
            MediaCapabilityProtocolV1.Code.MODULE_NOT_INSTALLED))
        assertFalse(BrowserMediaHandoff.isUnavailable(
            MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN))
    }

    @Test fun invalidPageHeaderIsNotPassedToMedia() {
        val play = BrowserMediaHandoff.playRequest(
            "https://cdn.example.org/film.mp4", "VIDEO", "example",
            mapOf("Referer" to "https://example.org/private?token=secret",
                "User-Agent" to ("bad" + 10.toChar() + "header"), "Cookie" to "secret")
        )
        assertNull(MediaCapabilityProtocolV1.validateRequest(play))
        assertFalse(play.arguments.containsKey("refererOrigin"))
        assertFalse(play.arguments.containsKey("userAgent"))
        assertFalse(play.arguments.containsKey("Cookie"))
        val http = BrowserMediaHandoff.playRequest(
            "http://cdn.example.org/film.mp4", "VIDEO", "example",
            mapOf("Referer" to "https://example.org/")
        )
        assertNull(MediaCapabilityProtocolV1.validateRequest(http))
        assertFalse(http.arguments.containsKey("refererOrigin"))
    }

    @Test fun signedEntrySelectsBrowserAndSubscriptionsScreens() {
        val controller=Robolectric.buildActivity(BrowserActivity::class.java).setup()
        try {
            val entry=BrowserZipEntry()
            assertEquals("OMNIFLOW_BROWSER_OK",entry.selfTest())
            assertTrue(entry.create(controller.get()) is BrowserScreen)
            controller.get().intent.putExtra("browserScreen","subscriptions")
            assertTrue(entry.create(controller.get()) is BrowserSubscriptionsScreen)
        } finally { controller.pause().stop().destroy() }
    }
}
