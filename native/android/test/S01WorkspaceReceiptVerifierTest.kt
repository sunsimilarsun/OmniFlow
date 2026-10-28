package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Source-only tests until Batch B consolidated native/SAF acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01WorkspaceReceiptVerifierTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val other = "550e8400-e29b-41d4-a716-446655440001"
    private val body = "知识点\r\n🧭\n末尾"
    private fun note() = S01LegacyNoteAudit.Note(
        id, 3, "学习笔记", body, "markdown", "user_authored", "full", null,
        "", ContentContract.sha256(body), 1, 4, null, true, false, null, null,
        emptyList(), emptyList(), emptyList(), emptyList())
    private fun bundle() = S01LegacyNoteContinuityCodec.encode(note())

    private fun observedReceipt(bundle: S01LegacyNoteContinuityCodec.Bundle): Map<String, Any?> =
        mapOf("protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "b05", "nativeId" to id,
            "sourceRevision" to 3L, "sourceHash" to bundle.sourceHash,
            "destinationLogicalPath" to "Notes/note-$id.md",
            "destinationHash" to bundle.markdownSha256,
            "fileFormatVersion" to "note.v2", "authorityState" to "staged",
            "checkedAt" to 42L, "lastErrorCode" to null,
            "headSha256" to "f".repeat(64), "generation" to 1L,
            "sourceRevisionChecked" to false, "authorityActivated" to false,
            "providerCasGuaranteed" to false, "pendingRecovery" to false,
            "fileObservationMatchesHead" to true,
            "stableObservedSha256" to bundle.markdownSha256,
            "state" to "observed_bytes", "content" to bundle.markdown.toByteArray(Charsets.UTF_8))
    private fun verify(r: Map<String, Any?>? = observedReceipt(bundle()),
                       latest: S01LegacyNoteAudit.Note? = note(),
                       b: S01LegacyNoteContinuityCodec.Bundle = bundle()) =
        S01WorkspaceReceiptVerifier.evaluate(b, latest, r)

    @Test fun exactS00ObservedMarkdownNeverBecomesLegacyFileAuthority() {
        val answer = verify()
        assertEquals(S01WorkspaceReceiptVerifier.Code.MARKDOWN_OBSERVED_COMPANION_REQUIRED,
            answer.code)
        assertTrue(answer.markdownReadbackMatched)
        assertFalse(answer.legacyMetadataDurablyVerified)
        assertFalse(answer.canClaimFilePrimary)
        assertFalse(answer.canClaimFullMigration)
    }

    @Test fun noReceiptOrOnlyStagedReceiptCannotClaimVerified() {
        assertEquals(S01WorkspaceReceiptVerifier.Code.NO_RECEIPT, verify(r = null).code)
        val raw = observedReceipt(bundle()) - setOf("content", "state")
        assertEquals(S01WorkspaceReceiptVerifier.Code.STAGED_NOT_READBACK,
            verify(r = raw).code)
    }

    @Test fun rejectsIncorrectS00ModuleAndStablePathAndSourceRevision() {
        val raw = observedReceipt(bundle())
        for (change in listOf(
            mapOf("module" to "b05.note"),
            mapOf("nativeId" to other),
            mapOf("destinationLogicalPath" to "Notes/note-other.md"),
            mapOf("sourceRevision" to 4L),
            mapOf("sourceHash" to "0".repeat(64)),
            mapOf("fileFormatVersion" to "note.v1")
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.WRONG_TARGET,
                verify(r = raw + change).code)
        }
    }

    @Test fun changedIncomingRelationFailsEvenWhenOriginalNoteRevisionUnchanged() {
        val changed = note().copy(incoming = listOf(S01LegacyNoteAudit.Edge(
            other, id, "references", "web", "note", null, null)))
        assertEquals(note().revision, changed.revision)
        assertEquals(S01WorkspaceReceiptVerifier.Code.SOURCE_CHANGED,
            verify(latest = changed).code)
        assertEquals(S01WorkspaceReceiptVerifier.Code.SOURCE_INVALID,
            verify(latest = note().copy(storedBodyHash = "a".repeat(64))).code)
        assertEquals(S01WorkspaceReceiptVerifier.Code.SOURCE_MISSING,
            verify(latest = null).code)
    }

    @Test fun tamperedOrUnexpectedlyActivatedReceiptsNeverPass() {
        val raw = observedReceipt(bundle())
        for (change in listOf(
            mapOf("authorityActivated" to true),
            mapOf("authorityState" to "file_primary"),
            mapOf("authorityState" to "verified")
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.UNEXPECTED_AUTHORITY,
                verify(r = raw + change).code)
        }
        for (change in listOf(
            mapOf("headSha256" to "broken"),
            mapOf("generation" to "1"),
            mapOf("checkedAt" to -1),
            mapOf("authorityActivated" to "false"),
            mapOf("providerCasGuaranteed" to null),
            mapOf("content" to bundle().markdown),
            mapOf("state" to "ok")
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.INVALID_RECEIPT,
                verify(r = raw + change).code)
        }
    }

    @Test fun wrongReadbackBytesOrDigestAreConflictsNotAcceptablePair() {
        val raw = observedReceipt(bundle())
        assertEquals(S01WorkspaceReceiptVerifier.Code.MARKDOWN_CHANGED,
            verify(r = raw + mapOf("content" to (bundle().markdown.toByteArray() + byteArrayOf(0)))).code)
        assertEquals(S01WorkspaceReceiptVerifier.Code.MARKDOWN_CHANGED,
            verify(r = raw + mapOf("destinationHash" to "b".repeat(64))).code)
        assertEquals(S01WorkspaceReceiptVerifier.Code.MARKDOWN_CHANGED,
            verify(r = raw + mapOf("stableObservedSha256" to "b".repeat(64))).code)
    }

    @Test fun pendingPermissionAndProviderErrorsStayVisibleWithRawCode() {
        val raw = observedReceipt(bundle())
        assertEquals(S01WorkspaceReceiptVerifier.Code.PARTIAL,
            verify(r = raw + mapOf("pendingRecovery" to true)).code)
        val denied = verify(r = raw + mapOf("authorityState" to "permission_lost",
            "lastErrorCode" to "PERMISSION_REVOKED", "content" to null))
        assertEquals(S01WorkspaceReceiptVerifier.Code.PERMISSION_LOST, denied.code)
        assertEquals("PERMISSION_REVOKED", denied.providerError)
        val collision = verify(r = raw + mapOf("authorityState" to "conflict",
            "lastErrorCode" to "UNTRACKED_STABLE_FILE", "content" to null))
        assertEquals(S01WorkspaceReceiptVerifier.Code.PROVIDER_CONFLICT, collision.code)
        assertEquals("UNTRACKED_STABLE_FILE", collision.providerError)
    }

    @Test fun v1ProtocolAndSecurityCapabilitiesAreStrictlyRequired() {
        val original = observedReceipt(bundle())
        for (receipt in listOf(
            original - "protocolVersion", original - "protocolFormat",
            original + ("protocolVersion" to 2),
            original + ("protocolFormat" to "omniflow.workspace-port.v2"),
            original + ("protocolVersion" to "1")
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.UNSUPPORTED_PROTOCOL,
                verify(r = receipt).code)
        }
        for (change in listOf(
            mapOf("sourceRevisionChecked" to true),
            mapOf("providerCasGuaranteed" to true)
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.UNEXPECTED_AUTHORITY,
                verify(r = original + change).code)
        }
    }

    @Test fun partialReceiptsCannotHideMalformedMarkersOrSpoofedErrors() {
        val raw = observedReceipt(bundle())
        for (change in listOf(
            mapOf("pendingRecovery" to "false"),
            mapOf("fileObservationMatchesHead" to 1),
            mapOf("generation" to 257L),
            mapOf("stableObservedSha256" to "abc"),
            mapOf("lastErrorCode" to "TOKEN=private"),
            mapOf("authorityState" to "unrecognized", "lastErrorCode" to "READ_ONLY")
        )) {
            assertEquals(S01WorkspaceReceiptVerifier.Code.INVALID_RECEIPT,
                verify(r = raw + change).code)
        }
        val stagedOnly = raw - setOf("content", "state")
        assertEquals(S01WorkspaceReceiptVerifier.Code.MARKDOWN_CHANGED,
            verify(r = stagedOnly + ("destinationHash" to "a".repeat(64))).code)
    }

    @Test fun tombstoneCannotBeConfusedWithAnOrdinaryStagingCandidate() {
        val deleted = note().copy(deletedAt = 8)
        val pair = S01LegacyNoteContinuityCodec.encode(deleted)
        assertEquals(S01WorkspaceReceiptVerifier.Code.TOMBSTONED,
            verify(b = pair, latest = deleted).code)
    }

    @Test fun malformedBundleIsRejectedEvenWithMatchingFakeReceipt() {
        val damaged = bundle().copy(markdown = bundle().markdown + " external edit")
        assertEquals(S01WorkspaceReceiptVerifier.Code.INVALID_BUNDLE,
            verify(b = damaged).code)
    }
}
