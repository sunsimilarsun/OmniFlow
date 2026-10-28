package dev.omniflow.omniflow.content

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** First D1b slice: a self-consistent ordinary NOTE copy, not a live Room snapshot or daily writer. */
internal object WorkspaceGroupCandidate {
    const val EXECUTOR_FORMAT = "omniflow.workspace-group-executor.v1"
    const val SCOPE = "single-note-gen1-candidate-copy"
    const val UPDATE_SCOPE = "single-note-versioned-update-candidate"

    class Payload(
        val manifest: WorkspaceGroupProtocol.Manifest,
        markdown: ByteArray, metadata: ByteArray,
        val note: S01LegacyNoteAudit.Note
    ) {
        private val markdownContent = markdown.copyOf()
        private val metadataContent = metadata.copyOf()
        val markdown: ByteArray get() = markdownContent.copyOf()
        val metadata: ByteArray get() = metadataContent.copyOf()
        val commitSha256: String get() = WorkspaceGroupProtocol.commitSha256(manifest)
    }

    fun utf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) { throw IllegalArgumentException("GROUP_INVALID_UTF8") }

    private fun decodeNote(markdown: ByteArray, metadata: ByteArray): S01LegacyNoteAudit.Note {
        require(markdown.size.toLong() in 1..WorkspaceGroupProtocol.MAX_MEMBER_BYTES &&
            metadata.size in 1..512 * 1024) { "GROUP_MEMBER_SIZE_LIMIT" }
        val note = S01LegacyNoteContinuityCodec.decode(utf8(markdown), utf8(metadata))
        require(note.deletedAt == null) { "GROUP_TOMBSTONE_NOT_SUPPORTED" }
        require(note.sources.none { it.owner == "b10_excerpt" }) { "GROUP_EXCERPT_NOT_SUPPORTED" }
        require(note.incoming.isEmpty() && note.outgoing.isEmpty()) { "GROUP_RELATIONS_NOT_SUPPORTED" }
        // Binary attachment discovery/capture is not implemented. Only the supplied NOTE pair is copied.
        return note
    }

    private fun snapshot(note: S01LegacyNoteAudit.Note): WorkspaceGroupProtocol.SourceSnapshot {
        val fingerprint = S01LegacyNoteAudit.sourceFingerprint(note)
        // These hashes describe a decoded single-note pair, NOT a transactionally frozen Room graph.
        return WorkspaceGroupProtocol.SourceSnapshot(note.revision, fingerprint,
            ContentContract.sha256("bundle-only-empty-graph.v1\u0000" + note.id + "\u0000" + fingerprint),
            ContentContract.sha256("bundle-only-note-pair.v1\u0000" + note.id))
    }

    private fun prepareVersion(markdown: ByteArray, metadata: ByteArray,
            parent: Payload?): Payload {
        val note = decodeNote(markdown, metadata)
        val entity = WorkspaceGroupProtocol.Entity("b05", note.id, WorkspaceGroupProtocol.Owner.NOTE)
        if (parent != null) {
            require(parent.note.id == note.id && parent.manifest.entity == entity) {
                "GROUP_PARENT_ENTITY_MISMATCH"
            }
            require(parent.manifest.generation < WorkspaceGroupHistory.MAX_COMMITS) {
                "GROUP_HISTORY_LIMIT"
            }
        }
        val manifest = WorkspaceGroupProtocol.Manifest(entity, snapshot(note),
            (parent?.manifest?.generation ?: 0L) + 1L, parent?.commitSha256, listOf(
                WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.MARKDOWN, markdown),
                WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.LEGACY_METADATA, metadata)
            ))
        if (parent != null) {
            WorkspaceGroupProtocol.checkParent(manifest, parent.manifest)
            require(manifest.source != parent.manifest.source ||
                WorkspaceGroupProtocol.memberSetSha256(manifest) !=
                    WorkspaceGroupProtocol.memberSetSha256(parent.manifest)) {
                "GROUP_NO_SOURCE_CHANGE"
            }
        }
        return validate(WorkspaceGroupProtocol.encode(manifest), markdown, metadata)
    }

    /** Explicit gen1 copy. Supplied data and its hash do not prove current Room freshness. */
    fun prepare(markdown: ByteArray, metadata: ByteArray): Payload =
        prepareVersion(markdown, metadata, null)

    /** Candidate generation 2+, parent must still be independently verified as the unique SAF tip. */
    fun prepareUpdate(parent: Payload, markdown: ByteArray, metadata: ByteArray): Payload =
        prepareVersion(markdown, metadata, parent)

    fun validate(manifestJson: String, markdown: ByteArray, metadata: ByteArray): Payload {
        val manifest = WorkspaceGroupProtocol.decode(manifestJson)
        // A valid manifest/member pair is not a valid chain: the S00 executor must
        // independently resolve every parent from verified files before publication.
        WorkspaceGroupProtocol.inspectMembers(manifest, listOf(
            WorkspaceGroupProtocol.ObservedMember(WorkspaceGroupProtocol.Role.MARKDOWN, markdown),
            WorkspaceGroupProtocol.ObservedMember(WorkspaceGroupProtocol.Role.LEGACY_METADATA, metadata)))
        val note = decodeNote(markdown, metadata)
        require(note.id == manifest.entity.nativeId && note.revision == manifest.source.rowRevision &&
            S01LegacyNoteAudit.sourceFingerprint(note) == manifest.source.fingerprintSha256) {
            "GROUP_SOURCE_BINDING_MISMATCH"
        }
        WorkspaceGroupPolicy.inspectOwnership(listOf(WorkspaceGroupPolicy.OwnershipClaim(
            manifest.entity, note.sources.map { WorkspaceGroupPolicy.SourceKey(it.owner, it.key) })))
        return Payload(manifest, markdown, metadata, note)
    }

    fun receipt(payload: Payload, state: String): Map<String, Any?> = mapOf(
        "protocolFormat" to EXECUTOR_FORMAT,
        "scope" to if (payload.manifest.generation == 1L) SCOPE else UPDATE_SCOPE,
        "generation" to payload.manifest.generation,
        "state" to state, "module" to payload.manifest.entity.module,
        "nativeId" to payload.note.id, "sourceRevision" to payload.note.revision,
        "sourceHash" to payload.manifest.source.fingerprintSha256,
        "candidateCommitSha256" to payload.commitSha256,
        "memberSetSha256" to WorkspaceGroupProtocol.memberSetSha256(payload.manifest),
        "sourceSnapshotSha256" to WorkspaceGroupProtocol.sourceSha256(payload.manifest.source),
        "authority" to "none", "authorityActivated" to false,
        "sourceFreshnessChecked" to false, "oldWriterFrozen" to false,
        "providerCasGuaranteed" to false, "stableFilesChanged" to 0,
        "wholeWorkspaceRestored" to false, "attachmentBytesIncluded" to false,
        "d2RestoreProof" to false, "domainPairDecoded" to true, "memberCount" to 2
    )
}
