package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** Tests operate on fresh journal keys; no Media3 side effects or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaCapabilityPortAdapterTest {
    private fun request(url: String = "https://example.test/video.mp4?sig=one") =
        MediaCapabilityProtocolV1.Request(
            MediaCapabilityProtocolV1.VERSION, "req-1", MediaCapabilityProtocolV1.Capability.PLAY,
            "test-" + UUID.randomUUID(), mapOf("url" to url, "kind" to "VIDEO")
        )

    @Test fun classImplementsCorePortWithPublicZeroArgConstructor() {
        val type = Class.forName("dev.omniflow.omniflow.MediaCapabilityPortAdapter")
        assertTrue(MediaCapabilityPort::class.java.isAssignableFrom(type))
        assertTrue(type.getConstructor().newInstance() is MediaCapabilityPort)
    }

    @Test fun journalPersistsPendingBeforeDispatchThenReplaysReceipt() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val initial = request()
        assertNull(MediaCapabilityMutationLedger.begin(app, initial))
        val pending = MediaCapabilityMutationLedger.begin(app,
            initial.copy(requestId = "req-2"))!!
        assertEquals(MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN, pending.code)
        assertEquals(MediaCapabilityProtocolV1.Outcome.UNKNOWN, pending.outcome)
        assertFalse(pending.toWire()["ok"] as Boolean)

        val accepted = MediaCapabilityProtocolV1.Receipt(initial.requestId, initial.capabilityId,
            initial.idempotencyKey, MediaCapabilityProtocolV1.Code.ACCEPTED, MediaCapabilityProtocolV1.Outcome.ACCEPTED,
            data = mapOf("state" to "opening"))
        assertTrue(MediaCapabilityMutationLedger.complete(app, initial, accepted))
        val replay = MediaCapabilityMutationLedger.begin(app,
            initial.copy(requestId = "req-3"))!!
        assertEquals("req-3", replay.requestId)
        assertEquals(MediaCapabilityProtocolV1.Code.ACCEPTED, replay.code)
        assertEquals("opening", replay.data["state"])
    }

    @Test fun sameKeyDifferentSignedUrlIsConflictWithoutNewAction() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val original = request()
        assertNull(MediaCapabilityMutationLedger.begin(app, original))
        val different = original.copy(requestId = "req-4",
            arguments = mapOf("url" to "https://example.test/video.mp4?sig=two",
                "kind" to "VIDEO"))
        val conflict = MediaCapabilityMutationLedger.begin(app, different)!!
        assertEquals(MediaCapabilityProtocolV1.Code.IDEMPOTENCY_CONFLICT, conflict.code)
        assertEquals(MediaCapabilityProtocolV1.Outcome.REJECTED, conflict.outcome)
        assertEquals(emptyMap<String, Any?>(), conflict.data)
    }

    @Test fun journalStoresFingerprintNotSignedUrlOrHeaders() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val initial = request()
        assertNull(MediaCapabilityMutationLedger.begin(app, initial))
        val all = app.getSharedPreferences("omniflow_media_capability_idempotency_v1",
            Context.MODE_PRIVATE).all
        val value = all[requireNotNull(initial.idempotencyKey)] as String
        assertFalse(value.contains("example.test"))
        assertFalse(value.contains("sig=one"))
        assertTrue(value.contains("fingerprint"))
    }

    @Test fun invalidRequestNeverStartsMediaSideEffect() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val invalid = request("file:///private/secret.mp4")
        var returned: MediaCapabilityProtocolV1.Receipt? = null
        MediaCapabilityPortAdapter().execute(app, invalid) { returned = it }
        assertEquals(MediaCapabilityProtocolV1.Code.INVALID_URL, returned?.code)
        assertEquals(MediaCapabilityProtocolV1.Outcome.REJECTED, returned?.outcome)
    }
}
