package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenFileRevisionPolicyTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private fun decide(
        existing: Boolean = true,
        occupied: Boolean = true,
        base: String? = a,
        disk: String? = a,
        next: String = b,
        oldRevision: Long? = 2,
        newRevision: Long = 3,
        formatChanged: Boolean = false
    ) = OpenFileRevisionPolicy.decide(
        existing, occupied, base, disk, next, oldRevision, newRevision, formatChanged
    )

    @Test fun newDocumentNeverOverwritesExistingName() {
        assertEquals(OpenFileRevisionPolicy.Verdict.CREATE, decide(false, false))
        assertEquals(OpenFileRevisionPolicy.Verdict.FILE_CONFLICT, decide(false, true))
    }

    @Test fun externalChangesWinOverStaleAppRevision() {
        assertEquals(OpenFileRevisionPolicy.Verdict.EXTERNAL_EDIT_CONFLICT, decide(disk = b))
        assertEquals(OpenFileRevisionPolicy.Verdict.STALE_REVISION, decide(newRevision = 1))
        assertEquals(OpenFileRevisionPolicy.Verdict.FORMAT_CHANGE_REQUIRED, decide(formatChanged = true))
    }

    @Test fun idempotentRetryRequiresSamePayload() {
        assertEquals(OpenFileRevisionPolicy.Verdict.UNCHANGED,
            decide(next = a, newRevision = 2))
        assertEquals(OpenFileRevisionPolicy.Verdict.REVISION_PAYLOAD_CONFLICT,
            decide(next = b, newRevision = 2))
        assertEquals(OpenFileRevisionPolicy.Verdict.WRITE_NEW_VERSION, decide())
    }

    @Test fun corruptInputsMustNotProduceWriteApproval() {
        assertThrows(IllegalArgumentException::class.java) { decide(base = "broken") }
        assertThrows(IllegalArgumentException::class.java) { decide(disk = "broken") }
        assertThrows(IllegalArgumentException::class.java) { decide(newRevision = 0) }
        assertThrows(IllegalArgumentException::class.java) { decide(oldRevision = null) }
    }

    @Test fun filenamesAreStableAndBoundedToKnownFormats() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        assertEquals("note-$id.md", OpenFileRevisionPolicy.noteFilename(id, "markdown"))
        assertEquals("note-$id.txt", OpenFileRevisionPolicy.noteFilename(id, "plain"))
        assertThrows(IllegalArgumentException::class.java) {
            OpenFileRevisionPolicy.noteFilename("../../escape", "markdown")
        }
    }
    @Test fun providerCapabilityMatrixIsConservative() {
        val missing = OpenSafProviderPolicy.Inspection(false, false, false)
        assertEquals("permission_lost", missing.immutableCreateState())
        assertEquals("PERMISSION_REVOKED", missing.stableReplacementError())
        val readOnly = OpenSafProviderPolicy.Inspection(true, false, true)
        assertEquals("read_only", readOnly.immutableCreateState())
        assertEquals("READ_ONLY", readOnly.stableReplacementError())
        val cannotCreate = OpenSafProviderPolicy.Inspection(true, true, false)
        assertEquals("unsupported", cannotCreate.immutableCreateState())
        val canCreate = OpenSafProviderPolicy.Inspection(true, true, true)
        assertEquals("create_candidate", canCreate.immutableCreateState())
        assertEquals(false, canCreate.receipt()["stableReplaceSupported"])
        assertEquals("none", canCreate.receipt()["authority"])
    }

    @Test fun documentWriteAndRenameFlagsNeverEnableUnsafeReplacement() {
        val allFlags = OpenSafProviderPolicy.Inspection(
            true, true, true, targetWritable = true,
            targetRenameable = true, targetDeletable = true
        )
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", allFlags.stableReplacementError())
        assertEquals(false, allFlags.receipt()["stableReplaceSupported"])
        val noWrite = allFlags.copy(targetWritable = false)
        assertEquals("READ_ONLY", noWrite.stableReplacementError())
        val unknownFlags = allFlags.copy(targetWritable = null, targetRenameable = null)
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", unknownFlags.stableReplacementError())
    }

    @Test fun creatingImmutableFilesDoesNotProveStablePrimaryAuthority() {
        val policy = OpenSafProviderPolicy.Inspection(true, true, true)
        assertEquals(true, policy.receipt()["immutableCreateCandidate"])
        assertEquals(false, policy.receipt()["stableReplaceSupported"])
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", policy.receipt()["stableReplaceError"])
    }

}
