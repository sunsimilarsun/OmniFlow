package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class WorkspaceGroupPolicyTest {
    private val f = WorkspaceGroupFixture
    private fun source(candidate: WorkspaceGroupProtocol.Manifest = f.manifest()) = WorkspaceGroupPolicy.SourceEvidence(
        candidate.entity, WorkspaceGroupProtocol.commitSha256(candidate), f.hash("durable domain freeze intent"),
        candidate.source, candidate.source, true, true, true)
    private fun backup(candidate: WorkspaceGroupProtocol.Manifest = f.manifest()) = WorkspaceGroupPolicy.BackupRestoreEvidence(
        candidate.entity, WorkspaceGroupProtocol.commitSha256(candidate), WorkspaceGroupProtocol.memberSetSha256(candidate),
        WorkspaceGroupProtocol.sourceSha256(candidate.source), f.hash("actual archive would be bound here"),
        f.hash("domain restore receipt would be bound here"), candidate.source, true, true, true)
    private fun routing(candidate: WorkspaceGroupProtocol.Manifest = f.manifest()) = WorkspaceGroupPolicy.RoutingEvidence(
        WorkspaceGroupProtocol.commitSha256(candidate), true, true, true, true)
    private fun review(candidate: WorkspaceGroupProtocol.Manifest = f.manifest(),
        source: WorkspaceGroupPolicy.SourceEvidence? = source(candidate),
        backup: WorkspaceGroupPolicy.BackupRestoreEvidence? = backup(candidate),
        routing: WorkspaceGroupPolicy.RoutingEvidence? = routing(candidate),
        readback: WorkspaceGroupProtocol.Readback? = f.readback(candidate)) =
        WorkspaceGroupPolicy.inspectActivationInputs(candidate, readback, source, backup, routing)
    private fun rejected(code: String, action: () -> Unit) {
        assertEquals(code, assertThrows(IllegalArgumentException::class.java) { action() }.message)
    }

    @Test fun normalNoteAndExcerptHaveOneStickyOwnerAndUnknownTombstonesAreBlocked() {
        assertEquals(WorkspaceGroupProtocol.Owner.NOTE, WorkspaceGroupPolicy.classifyNote(false, false))
        assertEquals(WorkspaceGroupProtocol.Owner.EXCERPT, WorkspaceGroupPolicy.classifyNote(true, false))
        assertEquals(WorkspaceGroupProtocol.Owner.EXCERPT,
            WorkspaceGroupPolicy.classifyNote(false, false, WorkspaceGroupProtocol.Owner.EXCERPT))
        assertEquals(WorkspaceGroupProtocol.Owner.EXCERPT,
            WorkspaceGroupPolicy.classifyNote(false, true, WorkspaceGroupProtocol.Owner.EXCERPT))
        rejected("GROUP_TOMBSTONE_OWNER_UNKNOWN") { WorkspaceGroupPolicy.classifyNote(false, true) }
    }

    @Test fun duplicateNoteAndExcerptOwnerOfSameUuidIsRejectedAndIdenticalClaimIsIdempotent() {
        val note = WorkspaceGroupPolicy.OwnershipClaim(f.entity, emptyList())
        WorkspaceGroupPolicy.inspectOwnership(listOf(note, note))
        rejected("GROUP_DUPLICATE_ENTITY_OWNER") {
            WorkspaceGroupPolicy.inspectOwnership(listOf(note,
                note.copy(entity = f.entity.copy(owner = WorkspaceGroupProtocol.Owner.EXCERPT))))
        }
    }

    @Test fun sourceOwnerKeyUniquenessRemainsGlobalAcrossDifferentEntities() {
        val key = WorkspaceGroupPolicy.SourceKey("browser", "saved-page:one")
        val note = WorkspaceGroupPolicy.OwnershipClaim(f.entity, listOf(key))
        rejected("GROUP_SOURCE_OWNER_KEY_COLLISION") {
            WorkspaceGroupPolicy.inspectOwnership(listOf(note, note.copy(entity = f.other)))
        }
        rejected("GROUP_DUPLICATE_SOURCE_IDENTITY") {
            WorkspaceGroupPolicy.inspectOwnership(listOf(note.copy(sourceKeys = listOf(key, key))))
        }
        WorkspaceGroupPolicy.inspectOwnership(listOf(note,
            note.copy(entity = f.other, sourceKeys = listOf(key.copy(sourceKey = "saved-page:two")))))
    }

    @Test fun matchingDeclaredInputsAreConsistentButNeverAuthorizePublicationOrActivation() {
        val first = review()
        val repeated = review()
        assertTrue(first.inputsConsistent)
        assertEquals(first, repeated)
        assertFalse(first.canPublish)
        assertFalse(first.authorityActivated)
        assertFalse(first.providerCasGuaranteed)
        assertTrue(first.unimplementedRequirements.contains("D1B_DURABLE_GROUP_WRITER"))
        assertTrue(first.unimplementedRequirements.contains("D2_AUTHORITY_COORDINATOR"))
    }

    @Test fun equalRowRevisionIncomingRelationChangeInvalidatesOldCandidateAndOldRestoreProof() {
        val old = f.manifest()
        val freshSource = old.source.copy(fingerprintSha256 = f.hash("incoming relation changed"),
            graphWatermarkSha256 = f.hash("changed graph watermark"))
        assertEquals(old.source.rowRevision, freshSource.rowRevision)
        val stale = review(old, source = source(old).copy(recheckedSource = freshSource))
        assertTrue(stale.inputBlockers.contains("GROUP_SOURCE_CHANGED_OR_UNBOUND"))
        val fresh = f.manifest(freshSource, 2, WorkspaceGroupProtocol.commitSha256(old))
        assertTrue(review(fresh, backup = backup(old)).inputBlockers.contains("GROUP_RESTORE_PROOF_MISMATCH"))
        assertTrue(review(fresh).inputsConsistent)
    }

    @Test fun largerGenerationOrRowRevisionCannotMakeAStaleSnapshotFresh() {
        val candidate = f.manifest(generation = 900, parent = f.hash("a declared parent"))
        val laterDomain = candidate.source.copy(rowRevision = 8, fingerprintSha256 = f.hash("actual current row"))
        val result = review(candidate, source = source(candidate).copy(recheckedSource = laterDomain))
        assertFalse(result.inputsConsistent)
        assertTrue(result.inputBlockers.contains("GROUP_SOURCE_CHANGED_OR_UNBOUND"))
        assertFalse(result.canPublish)
    }

    @Test fun finalSourceProofMustBindScopeGraphEntityAndExactCandidateCommit() {
        val proof = source()
        listOf(
            proof.copy(entity = f.other),
            proof.copy(candidateCommitSha256 = f.hash("different candidate")),
            proof.copy(frozenSource = proof.frozenSource.copy(scopeSha256 = f.hash("hidden incoming endpoint"))),
            proof.copy(recheckedSource = proof.recheckedSource.copy(graphWatermarkSha256 = f.hash("new graph only")))
        ).forEach { invalid -> assertTrue(review(source = invalid).inputBlockers.contains("GROUP_SOURCE_CHANGED_OR_UNBOUND")) }
    }

    @Test fun booleansForFreezeAndDomainDecodeAreRequiredButAreNotExecutableEvidence() {
        assertTrue(review(source = source().copy(writerGuardsInSameTransaction = false)).inputBlockers.contains("GROUP_SOURCE_NOT_FROZEN"))
        assertTrue(review(source = source().copy(freezeStillHeld = false)).inputBlockers.contains("GROUP_SOURCE_NOT_FROZEN"))
        assertTrue(review(source = source().copy(domainMembersDecodedAndMatched = false)).inputBlockers.contains("GROUP_DOMAIN_DECODE_REQUIRED"))
        assertFalse(review(source = source()).authorityActivated)
    }

    @Test fun backupForWrongCommitMemberSetSourceOrIdentityCannotUnlockCandidate() {
        val evidence = backup()
        listOf(
            evidence.copy(candidateCommitSha256 = f.hash("old commit")),
            evidence.copy(memberSetSha256 = f.hash("markdown without metadata")),
            evidence.copy(sourceSnapshotSha256 = f.hash("old snapshot")),
            evidence.copy(restoredSource = evidence.restoredSource.copy(rowRevision = 6)),
            evidence.copy(entity = f.other)
        ).forEach { invalid -> assertTrue(review(backup = invalid).inputBlockers.contains("GROUP_RESTORE_PROOF_MISMATCH")) }
    }

    @Test fun restoreMustBeCompleteInEmptyWorkspaceAndReadAfterRestart() {
        listOf(backup().copy(completeDeclaredScope = false), backup().copy(restoredIntoEmptyWorkspace = false),
            backup().copy(independentlyReadAfterRestart = false)).forEach { invalid ->
            assertTrue(review(backup = invalid).inputBlockers.contains("GROUP_RESTORE_NOT_PROVEN"))
        }
    }

    @Test fun missingEvidenceAndUnboundMemberReadbackFailClosed() {
        val result = review(source = null, backup = null, routing = null, readback = null)
        assertEquals(setOf("GROUP_MEMBER_READBACK_REQUIRED", "GROUP_SOURCE_EVIDENCE_REQUIRED",
            "GROUP_RESTORE_EVIDENCE_REQUIRED", "GROUP_ROUTING_EVIDENCE_REQUIRED"), result.inputBlockers.toSet())
        assertTrue(review(readback = f.readback().copy(candidateCommitSha256 = f.hash("another group")))
            .inputBlockers.contains("GROUP_MEMBER_READBACK_UNBOUND"))
        assertTrue(review(readback = f.readback().copy(checkedMemberCount = 1))
            .inputBlockers.contains("GROUP_MEMBER_READBACK_UNBOUND"))
    }

    @Test fun unifiedRoutingAndRecoveryMustBeReadyBeforeActivation() {
        listOf(routing().copy(unifiedNotesFacadeReady = false),
            routing().copy(exactIdentityReadAndLegacyWriteRejectionChecked = false),
            routing().copy(recoverableAuthorityRoutingChecked = false),
            routing().copy(indexRebuildChecked = false),
            routing().copy(candidateCommitSha256 = f.hash("wrong route target"))).forEach { invalid ->
            assertTrue(review(routing = invalid).inputBlockers.contains("GROUP_ROUTING_NOT_READY"))
        }
    }

    @Test fun externalMarkdownChangesArePreservedAsCandidatesNeverSilentlyNormalizedOrOverwritten() {
        val hash = WorkspaceGroupProtocol.bytesSha256(f.markdown)
        val unchanged = WorkspaceGroupPolicy.inspectExternalEdit(hash, f.markdown, f.entity, f.entity)
        assertEquals(WorkspaceGroupPolicy.ExternalState.UNCHANGED, unchanged.state)
        val external = "# Changed in an ordinary editor\r\nunknown_frontmatter: retained\r\n".toByteArray()
        val candidate = WorkspaceGroupPolicy.inspectExternalEdit(hash, external, f.entity, f.entity)
        assertEquals(WorkspaceGroupPolicy.ExternalState.PRESERVE_IMPORT_CANDIDATE, candidate.state)
        assertTrue(candidate.preserveRawBytes)
        assertTrue(candidate.needsUserReview)
        assertFalse(candidate.canNormalizeTrustedReader)
        assertFalse(candidate.canOverwriteStable)
        assertEquals(WorkspaceGroupPolicy.ExternalState.PRESERVE_UNPARSED,
            WorkspaceGroupPolicy.inspectExternalEdit(hash, external, f.entity, null).state)
        assertEquals(WorkspaceGroupPolicy.ExternalState.IDENTITY_CONFLICT,
            WorkspaceGroupPolicy.inspectExternalEdit(hash, external, f.entity, f.other).state)
    }

    @Test fun providerFlagsNeverImplyCasOrAStableOverwritePermission() {
        for (write in listOf(false, true)) for (rename in listOf(false, true)) {
            val boundary = WorkspaceGroupPolicy.ProviderBoundary(write, rename)
            assertFalse(boundary.providerCasGuaranteed)
            assertFalse(boundary.canOverwriteStable)
            assertFalse(boundary.canAppendWithThisImplementation)
            assertTrue(boundary.acceptanceRequired)
        }
    }
}
