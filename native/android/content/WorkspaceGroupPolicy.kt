package dev.omniflow.omniflow.content

/**
 * Pure consistency gates for D1a. Evidence is supplied by trusted future domain/restore adapters;
 * a hash or caller-provided boolean cannot establish that a transaction, restore or SAF write ran.
 * No result of this object authorizes publication, overwrite, writer freeze or authority activation.
 */
internal object WorkspaceGroupPolicy {
    private const val MAX_OWNERSHIP_CLAIMS = 2000
    data class SourceKey(val owner: String, val sourceKey: String)
    data class OwnershipClaim(
        val entity: WorkspaceGroupProtocol.Entity,
        val sourceKeys: List<SourceKey>
    )

    /** Once registered, owner survives source unlink/delete/restore; unknown old tombstones block. */
    fun classifyNote(hasExcerptSource: Boolean, tombstoned: Boolean,
        registeredOwner: WorkspaceGroupProtocol.Owner? = null): WorkspaceGroupProtocol.Owner {
        if (registeredOwner != null) return registeredOwner
        require(!tombstoned) { "GROUP_TOMBSTONE_OWNER_UNKNOWN" }
        return if (hasExcerptSource) WorkspaceGroupProtocol.Owner.EXCERPT else WorkspaceGroupProtocol.Owner.NOTE
    }

    /** Identical repeated claims are idempotent; different owners or global source owners conflict. */
    fun inspectOwnership(claims: List<OwnershipClaim>) {
        require(claims.size in 1..MAX_OWNERSHIP_CLAIMS) { "GROUP_OWNERSHIP_SCOPE_LIMIT" }
        val entityOwners = linkedMapOf<Pair<String, String>, WorkspaceGroupProtocol.Owner>()
        val sourceOwners = linkedMapOf<String, Pair<String, String>>()
        for (claim in claims) {
            WorkspaceGroupProtocol.validateEntity(claim.entity)
            require(claim.sourceKeys.size <= 64) { "GROUP_SOURCE_IDENTITY_LIMIT" }
            val key = claim.entity.module to claim.entity.nativeId
            val previous = entityOwners.put(key, claim.entity.owner)
            require(previous == null || previous == claim.entity.owner) { "GROUP_DUPLICATE_ENTITY_OWNER" }
            val fingerprints = claim.sourceKeys.map {
                ContentContract.sourceFingerprint(it.owner, it.sourceKey)
            }
            require(fingerprints.toSet().size == fingerprints.size) { "GROUP_DUPLICATE_SOURCE_IDENTITY" }
            for (fingerprint in fingerprints) {
                val previousEntity = sourceOwners.put(fingerprint, key)
                require(previousEntity == null || previousEntity == key) { "GROUP_SOURCE_OWNER_KEY_COLLISION" }
            }
        }
    }

    data class SourceEvidence(
        val entity: WorkspaceGroupProtocol.Entity,
        val candidateCommitSha256: String,
        val durableFreezeIntentSha256: String,
        val frozenSource: WorkspaceGroupProtocol.SourceSnapshot,
        val recheckedSource: WorkspaceGroupProtocol.SourceSnapshot,
        val writerGuardsInSameTransaction: Boolean,
        val freezeStillHeld: Boolean,
        val domainMembersDecodedAndMatched: Boolean
    )

    data class BackupRestoreEvidence(
        val entity: WorkspaceGroupProtocol.Entity,
        val candidateCommitSha256: String,
        val memberSetSha256: String,
        val sourceSnapshotSha256: String,
        val backupArchiveSha256: String,
        val restoreReceiptSha256: String,
        val restoredSource: WorkspaceGroupProtocol.SourceSnapshot,
        val completeDeclaredScope: Boolean,
        val restoredIntoEmptyWorkspace: Boolean,
        val independentlyReadAfterRestart: Boolean
    )

    data class RoutingEvidence(
        val candidateCommitSha256: String,
        val unifiedNotesFacadeReady: Boolean,
        val exactIdentityReadAndLegacyWriteRejectionChecked: Boolean,
        val recoverableAuthorityRoutingChecked: Boolean,
        val indexRebuildChecked: Boolean
    )

    data class Review(val inputBlockers: List<String>) {
        val inputsConsistent: Boolean get() = inputBlockers.isEmpty()
        val canPublish: Boolean get() = false
        val authorityActivated: Boolean get() = false
        val providerCasGuaranteed: Boolean get() = false
        val unimplementedRequirements: List<String> get() = listOf(
            "D1B_DURABLE_GROUP_WRITER", "D1C_PROVIDER_AND_EXTERNAL_EDIT_ACCEPTANCE", "D2_AUTHORITY_COORDINATOR"
        )
    }

    /** Exact equality after domain-owned freeze/recheck, never generation or mtime ordering. */
    fun inspectActivationInputs(
        candidate: WorkspaceGroupProtocol.Manifest,
        readback: WorkspaceGroupProtocol.Readback?,
        source: SourceEvidence?, backup: BackupRestoreEvidence?, routing: RoutingEvidence?
    ): Review {
        WorkspaceGroupProtocol.validate(candidate)
        val commit = WorkspaceGroupProtocol.commitSha256(candidate)
        val blockers = mutableListOf<String>()
        if (readback == null) {
            blockers += "GROUP_MEMBER_READBACK_REQUIRED"
        } else if (readback.candidateCommitSha256 != commit ||
            readback.memberSetSha256 != WorkspaceGroupProtocol.memberSetSha256(candidate) ||
            readback.checkedMemberCount != candidate.members.size) {
            blockers += "GROUP_MEMBER_READBACK_UNBOUND"
        }
        if (source == null) {
            blockers += "GROUP_SOURCE_EVIDENCE_REQUIRED"
        } else {
            WorkspaceGroupProtocol.validateEntity(source.entity)
            WorkspaceGroupProtocol.validateSource(source.frozenSource)
            WorkspaceGroupProtocol.validateSource(source.recheckedSource)
            WorkspaceGroupProtocol.requireSha(source.candidateCommitSha256)
            WorkspaceGroupProtocol.requireSha(source.durableFreezeIntentSha256)
            if (source.entity != candidate.entity || source.candidateCommitSha256 != commit ||
                source.frozenSource != candidate.source || source.recheckedSource != candidate.source)
                blockers += "GROUP_SOURCE_CHANGED_OR_UNBOUND"
            if (!source.writerGuardsInSameTransaction || !source.freezeStillHeld)
                blockers += "GROUP_SOURCE_NOT_FROZEN"
            if (!source.domainMembersDecodedAndMatched) blockers += "GROUP_DOMAIN_DECODE_REQUIRED"
        }
        if (backup == null) {
            blockers += "GROUP_RESTORE_EVIDENCE_REQUIRED"
        } else {
            WorkspaceGroupProtocol.validateEntity(backup.entity)
            WorkspaceGroupProtocol.validateSource(backup.restoredSource)
            listOf(backup.candidateCommitSha256, backup.memberSetSha256, backup.sourceSnapshotSha256,
                backup.backupArchiveSha256, backup.restoreReceiptSha256).forEach(WorkspaceGroupProtocol::requireSha)
            if (backup.entity != candidate.entity || backup.candidateCommitSha256 != commit ||
                backup.memberSetSha256 != WorkspaceGroupProtocol.memberSetSha256(candidate) ||
                backup.sourceSnapshotSha256 != WorkspaceGroupProtocol.sourceSha256(candidate.source) ||
                backup.restoredSource != candidate.source) blockers += "GROUP_RESTORE_PROOF_MISMATCH"
            if (!backup.completeDeclaredScope || !backup.restoredIntoEmptyWorkspace ||
                !backup.independentlyReadAfterRestart) blockers += "GROUP_RESTORE_NOT_PROVEN"
        }
        if (routing == null) {
            blockers += "GROUP_ROUTING_EVIDENCE_REQUIRED"
        } else {
            WorkspaceGroupProtocol.requireSha(routing.candidateCommitSha256)
            if (routing.candidateCommitSha256 != commit || !routing.unifiedNotesFacadeReady ||
                !routing.exactIdentityReadAndLegacyWriteRejectionChecked ||
                !routing.recoverableAuthorityRoutingChecked || !routing.indexRebuildChecked)
                blockers += "GROUP_ROUTING_NOT_READY"
        }
        return Review(blockers.toList())
    }

    enum class ExternalState { UNCHANGED, PRESERVE_IMPORT_CANDIDATE, PRESERVE_UNPARSED, IDENTITY_CONFLICT }
    data class ExternalReview(val state: ExternalState, val observedSha256: String) {
        val preserveRawBytes: Boolean get() = state != ExternalState.UNCHANGED
        val needsUserReview: Boolean get() = state != ExternalState.UNCHANGED
        val canOverwriteStable: Boolean get() = false
        val canNormalizeTrustedReader: Boolean get() = false
    }

    /** Does not parse/normalize Markdown or copy bytes; the future adapter must retain originals. */
    fun inspectExternalEdit(
        expectedSha256: String, observed: ByteArray,
        expectedEntity: WorkspaceGroupProtocol.Entity, parsedEntity: WorkspaceGroupProtocol.Entity?
    ): ExternalReview {
        WorkspaceGroupProtocol.requireSha(expectedSha256)
        WorkspaceGroupProtocol.validateEntity(expectedEntity)
        require(observed.size.toLong() <= WorkspaceGroupProtocol.MAX_MEMBER_BYTES) { "GROUP_EXTERNAL_SIZE_LIMIT" }
        if (parsedEntity != null) WorkspaceGroupProtocol.validateEntity(parsedEntity)
        val hash = WorkspaceGroupProtocol.bytesSha256(observed)
        val state = when {
            hash == expectedSha256 -> ExternalState.UNCHANGED
            parsedEntity == null -> ExternalState.PRESERVE_UNPARSED
            parsedEntity != expectedEntity -> ExternalState.IDENTITY_CONFLICT
            else -> ExternalState.PRESERVE_IMPORT_CANDIDATE
        }
        return ExternalReview(state, hash)
    }

    data class ProviderBoundary(val providerReportsWrite: Boolean, val providerReportsRename: Boolean) {
        // Flags, repeated hash reads, or a consistent manifest never establish portable CAS.
        val canAppendWithThisImplementation: Boolean get() = false
        val canOverwriteStable: Boolean get() = false
        val providerCasGuaranteed: Boolean get() = false
        val acceptanceRequired: Boolean get() = true
    }
}
