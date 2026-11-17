package dev.omniflow.media

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaTrialWireInteropTest {
    @Test fun receiverConsumesTheExactBrowserV3PageFixtureWithoutMergingGroups() {
        val wire = javaClass.getResource("/media-trial-v3/page-request.json")!!.readText().trim()
        val received = MediaTrialPlaybackContract.decodeRequest(wire)
        assertEquals(wire, MediaTrialPlaybackContract.encode(received))
        assertEquals(3, received.version)
        assertEquals("video", received.selectedResourceId)
        assertEquals(2, received.candidates.size)
        assertEquals(listOf(2, 1), received.pageResources.map { it.candidates.size })
        assertEquals("https://frame.example/", received.pageResources[1].pageUrl)
        assertEquals("audio=synthetic-only", received.pageResources[1].candidates.single().requestContext!!.headers["Cookie"])
    }
    private fun fixture(name: String) = javaClass.getResource("/media-trial-v2/$name.json")!!.readText().trim()

    @Test fun actualMediaReceiverAcceptsExactBrowserEncoderFixtureAndKeepsCandidateContexts() {
        val json = fixture("request")
        val received = MediaTrialPlaybackContract.decodeRequest(json)
        assertEquals(json, MediaTrialPlaybackContract.encode(received))
        assertEquals(2, received.candidates.size)
        assertEquals("interop-trial-20261110", received.requestId)
        assertNotEquals(received.candidates[0].requestContext!!.resourceOrigin, received.candidates[1].requestContext!!.resourceOrigin)
    }
    @Test fun actualMediaReceiptSerializerMatchesBrowserReceiverFixtures() {
        for ((file, status, reason) in listOf(Triple("accepted-receipt", "accepted", null),
            Triple("unsupported-receipt", "rejected", "UNSUPPORTED_VERSION"))) {
            val expected = JSONObject(fixture(file))
            val actual = JSONObject(MediaHandoffContract.Receipt("interop-trial-20261110", status, reason = reason).toJson())
            assertEquals(expected.keys().asSequence().toSet(), actual.keys().asSequence().toSet())
            for (key in expected.keys()) assertEquals(expected.get(key), actual.get(key))
        }
    }

    @Test fun actualMediaReceiverAcceptsExactSingleResourceSaveFixture() {
        val json = fixture("save-request")
        val received = MediaTrialPlaybackContract.decodeRequest(json)
        assertEquals("save", received.operation)
        assertEquals(1, received.candidates.size)
        assertEquals("interop-save-20261110", received.requestId)
        assertEquals(json, MediaTrialPlaybackContract.encode(received))
    }
}
