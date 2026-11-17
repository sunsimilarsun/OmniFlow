package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserMediaDocumentSnapshotTest {
    private fun encoded(frames: JSONArray = JSONArray(), media: JSONArray = JSONArray()) =
        JSONObject.quote(JSONObject().put("frames", frames).put("media", media).toString())

    @Test fun parsesOneEnvelopeWithSeparateFrameAndMediaEvidence() {
        val snapshot = BrowserMediaDocumentSnapshot.parse(encoded(
            JSONArray().put(JSONObject().put("documentUrl", "https://embed.example/player")
                .put("parentDocumentUrl", "https://page.example/watch")),
            JSONArray().put(JSONObject().put("url", "https://cdn.example/video.mp4"))))!!
        assertTrue(snapshot.hasFrameSnapshot)
        assertEquals("https://embed.example/player", snapshot.frames.single().documentUrl)
        assertEquals(1, snapshot.media.length())
    }

    @Test fun legacyMediaArrayCannotRegisterFrameTrust() {
        val snapshot = BrowserMediaDocumentSnapshot.parse(JSONObject.quote("[]"))!!
        assertFalse(snapshot.hasFrameSnapshot)
        assertTrue(snapshot.frames.isEmpty())
    }

    @Test fun malformedOrIncompleteEnvelopeDoesNotClearFrameOwnership() {
        for (raw in listOf("null", "{}", "\"broken\"", JSONObject.quote("{}"),
            JSONObject.quote("{\"frames\":[],\"media\":null}")))
            assertNull(raw, BrowserMediaDocumentSnapshot.parse(raw))
    }

    @Test fun rejectsOversizePayloadBeforeParsingRowsAndBoundsFrames() {
        assertNull(BrowserMediaDocumentSnapshot.parse(JSONObject.quote("x".repeat(84 * 1024))))
        val frames = JSONArray()
        repeat(40) { frames.put(JSONObject().put("documentUrl", "https://frame.example/$it")
            .put("parentDocumentUrl", "https://page.example/watch")) }
        assertEquals(BrowserMediaFrameSources.MAX_FRAMES,
            BrowserMediaDocumentSnapshot.parse(encoded(frames))!!.frames.size)
    }
}
