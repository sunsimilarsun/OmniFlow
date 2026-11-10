package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** The identical UTF-8 fixtures are consumed by MediaTrialWireInteropTest in the Media build. */
class BrowserTrialWireInteropTest {
    private val requestId = "interop-trial-20261110"
    private fun fixture(name: String): String = requireNotNull(javaClass.classLoader)
        .getResourceAsStream("media-trial-v2/$name.json")!!.bufferedReader(Charsets.UTF_8).use { it.readText().trimEnd() }

    @Test fun actualBrowserEncoderProducesTheExactMediaReceiverFixture() {
        val first = BrowserTrialPlaybackContract.Candidate(
            "https://cdn.example/master.m3u8?sig=a%2Bb&track=1&track=2", "示例 1080p", "application/vnd.apple.mpegurl",
            BrowserTrialPlaybackContract.RequestContext("https://cdn.example/", linkedMapOf(
                "User-Agent" to "OmniFlow-Synthetic/2", "Referer" to "https://page.example/watch?id=synthetic",
                "Origin" to "https://page.example", "Cookie" to "sid=synthetic-only")))
        val backup = BrowserTrialPlaybackContract.Candidate(
            "https://backup.example/video.mp4?token=synthetic", "备用 720p", "video/mp4",
            BrowserTrialPlaybackContract.RequestContext("https://backup.example/", linkedMapOf(
                "User-Agent" to "OmniFlow-Synthetic/2", "Cookie" to "backup=synthetic-only")))
        val request = BrowserTrialPlaybackContract.prepare("https://page.example/watch?id=synthetic#position",
            listOf(first, backup), requestId)
        assertEquals(fixture("request"), BrowserTrialPlaybackContract.encode(request))
    }

    @Test fun actualBrowserReceiptDecoderConsumesMediaAcceptedAndUnsupportedVersionFixtures() {
        val accepted = BrowserMediaHandoffContract.decodeReceipt(fixture("accepted-receipt"), requestId)
        assertEquals(BrowserMediaHandoffContract.ReceiptState.ACCEPTED,
            BrowserMediaHandoffContract.receiptState(accepted, true))
        assertNull(accepted.taskId)
        assertNull(accepted.reason)
        val rejected = BrowserMediaHandoffContract.decodeReceipt(fixture("unsupported-receipt"), requestId)
        assertEquals(BrowserMediaHandoffContract.ReceiptState.REJECTED,
            BrowserMediaHandoffContract.receiptState(rejected, false))
        assertEquals("unsupported_version", rejected.reason)
    }

    @Test fun saveEncoderMatchesTheSingleResourceMediaFixture() {
        val play = BrowserTrialPlaybackContract.decodeRequest(fixture("request"))
        val save = BrowserTrialPlaybackContract.prepare(play.pageUrl, play.candidates.take(1),
            "interop-save-20261110", operation = "save")
        assertEquals(fixture("save-request"), BrowserTrialPlaybackContract.encode(save))
    }
}
