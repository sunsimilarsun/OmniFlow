package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01LegacyNoteStagingPreflightTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val other = "550e8400-e29b-41d4-a716-446655440001"
    private val body = "原生\r\n\uD83E\uDDE0 内容"
    private fun note() = S01LegacyNoteAudit.Note(
        id, 2, "Title", body, "markdown", "user_authored", "full",
        null, "", ContentContract.sha256(body), 0, 5, null,
        false, true, null, null,
        emptyList(), emptyList(), emptyList(), emptyList())
    private val writing = S01LegacyNoteStagingPreflight.ProviderAccess.READ_WRITE
    private fun decision(source: S01LegacyNoteAudit.Note = note(),
                         readback: S01LegacyNoteStagingPreflight.Readback? = null,
                         access: S01LegacyNoteStagingPreflight.ProviderAccess = writing) =
        S01LegacyNoteStagingPreflight.check(
            S01LegacyNoteContinuityCodec.encode(note()), source, access, readback)

    @Test fun transferIsDomainDtoWithExactUtf8HashesNotAWriterOrCommit() {
        val pair = S01LegacyNoteContinuityCodec.encode(note())
        val request = S01LegacyNoteStagingPreflight.transfer(pair)
        assertEquals("b05", request.module)
        assertEquals("Notes/note-$id.md", request.logicalPath)
        assertFalse(request.companionStagingSupported)
        assertEquals(setOf("module", "nativeId", "logicalPath", "sourceRevision",
            "sourceHash", "formatVersion"), request.s00TargetForInspection().keys)
        assertEquals("b05", request.s00TargetForInspection()["module"])
        assertEquals("Notes/note-$id.md", request.s00TargetForInspection()["logicalPath"])
        assertEquals(id, request.nativeId)
        assertEquals(2L, request.sourceRevision)
        assertEquals(pair.sourceHash, request.sourceHash)
        assertEquals("note.v2", request.fileFormat)
        assertEquals(listOf("markdown", "legacy_metadata"), request.artifacts.map { it.role })
        request.artifacts.forEach { artifact ->
            assertEquals(artifact.sha256, ContentContract.sha256(
                String(artifact.bytes, Charsets.UTF_8)))
        }
        // Mutation of the caller's returned bytes cannot alter the transfer object.
        val independent = request.artifacts[0].bytes
        independent[0] = (independent[0].toInt() xor 0x01).toByte()
        assertEquals(pair.markdown, String(request.artifacts[0].bytes, Charsets.UTF_8))
        val step = decision()
        assertEquals(S01LegacyNoteStagingPreflight.Code.NOT_STAGED, step.code)
        assertTrue(step.canRequestStaging)
        assertFalse(step.isActivated)
    }

    @Test fun snapshotWatermarkReusesExistingAuditManifestWithoutExposingUserBody() {
        val audit = S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(
            3, 500L, listOf(note()), 0))
        val seal = S01LegacyNoteStagingPreflight.watermark(audit)
        assertEquals("b05.note", seal.module)
        assertEquals(1, seal.sourceCount)
        assertEquals(0, seal.relationCount)
        assertEquals(ContentContract.sha256(S01LegacyNoteAuditManifest.encode(audit)),
            seal.auditManifestSha256)
        assertEquals(500L, seal.capturedAt)
    }

    @Test fun exactReadbackIsOnlyByteMatchAndNeverActivation() {
        val pair = S01LegacyNoteContinuityCodec.encode(note())
        val result = decision(readback = S01LegacyNoteStagingPreflight.Readback(
            pair.markdown.toByteArray(Charsets.UTF_8), pair.supplement.toByteArray(Charsets.UTF_8), true))
        assertEquals(S01LegacyNoteStagingPreflight.Code.READBACK_BYTES_MATCH, result.code)
        assertFalse(result.isActivated)
        assertFalse(result.canRequestStaging)
    }

    @Test fun sourceFreshnessDetectsIncomingEdgeWithoutNoteRevisionIncrement() {
        val changed = note().copy(incoming = listOf(S01LegacyNoteAudit.Edge(
            other, id, "derived_from", "web", "note", null, null)))
        assertEquals(note().revision, changed.revision)
        assertEquals(note().storedBodyHash, changed.storedBodyHash)
        assertEquals(S01LegacyNoteStagingPreflight.Code.SOURCE_CHANGED, decision(changed).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.SOURCE_CHANGED,
            decision(note().copy(title = "other")).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.SOURCE_INVALID,
            decision(note().copy(storedBodyHash = "f".repeat(64))).code)
    }

    @Test fun providerAccessFailClosedAndMissingSourceIsNotSilentlyRecreated() {
        for ((access, expected) in listOf(
            S01LegacyNoteStagingPreflight.ProviderAccess.PERMISSION_LOST to S01LegacyNoteStagingPreflight.Code.PERMISSION_REVOKED,
            S01LegacyNoteStagingPreflight.ProviderAccess.READ_ONLY to S01LegacyNoteStagingPreflight.Code.READ_ONLY,
            S01LegacyNoteStagingPreflight.ProviderAccess.UNSUPPORTED to S01LegacyNoteStagingPreflight.Code.PROVIDER_UNSUPPORTED)) {
            assertEquals(expected, decision(access = access).code)
            assertFalse(decision(access = access).canRequestStaging)
        }
        val pair = S01LegacyNoteContinuityCodec.encode(note())
        assertEquals(S01LegacyNoteStagingPreflight.Code.SOURCE_MISSING,
            S01LegacyNoteStagingPreflight.check(pair, null, writing).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.TOMBSTONED,
            decision(note().copy(deletedAt = 10)).code)
    }

    @Test fun missingOrExternallyChangedTargetPreservesBothCandidates() {
        val pair = S01LegacyNoteContinuityCodec.encode(note())
        val m = pair.markdown.toByteArray(Charsets.UTF_8)
        val s = pair.supplement.toByteArray(Charsets.UTF_8)
        assertEquals(S01LegacyNoteStagingPreflight.Code.PARTIAL_READBACK,
            decision(readback = S01LegacyNoteStagingPreflight.Readback(m, null, true)).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.PARTIAL_READBACK,
            decision(readback = S01LegacyNoteStagingPreflight.Readback(null, s, true)).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.TARGET_MOVED,
            decision(readback = S01LegacyNoteStagingPreflight.Readback(m, s, false)).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.TARGET_CONFLICT,
            decision(readback = S01LegacyNoteStagingPreflight.Readback(m + byteArrayOf(0), s, true)).code)
        assertEquals(S01LegacyNoteStagingPreflight.Code.TARGET_CONFLICT,
            decision(readback = S01LegacyNoteStagingPreflight.Readback(m, s + byteArrayOf(0), true)).code)
    }

    @Test fun malformedCallerBundleCannotPassReadbackPreflight() {
        val pair = S01LegacyNoteContinuityCodec.encode(note())
        assertEquals(S01LegacyNoteStagingPreflight.Code.INVALID_BUNDLE,
            S01LegacyNoteStagingPreflight.check(
                pair.copy(markdown = pair.markdown + " changed"), note(), writing).code)
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteStagingPreflight.transfer(pair.copy(sourceHash = "0".repeat(64)))
        }
    }
}
