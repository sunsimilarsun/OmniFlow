package dev.omniflow.omniflow.content

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** First D1b slice: a self-consistent ordinary NOTE copy, not a live Room snapshot or daily writer. */
internal object WorkspaceGroupCandidate {
    const val EXECUTOR_FORMAT = "omniflow.workspace-group-executor.v1"
    const val SCOPE = "single-note-gen1-candidate-copy"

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

    /** Convenience for an explicit advanced copy: hashes describe the supplied bundle, not Room freshness. */
    fun prepare(markdown: ByteArray, metadata: ByteArray): Payload {
        val note = decodeNote(markdown, metadata)
        val fingerprint = S01LegacyNoteAudit.sourceFingerprint(note)
        val entity = WorkspaceGroupProtocol.Entity("b05", note.id, WorkspaceGroupProtocol.Owner.NOTE)
        val source = WorkspaceGroupProtocol.SourceSnapshot(note.revision, fingerprint,
            ContentContract.sha256("bundle-only-empty-graph.v1\u0000" + note.id + "\u0000" + fingerprint),
            ContentContract.sha256("bundle-only-note-pair.v1\u0000" + note.id))
        return validate(WorkspaceGroupProtocol.encode(WorkspaceGroupProtocol.Manifest(
            entity, source, 1, null, listOf(
                WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.MARKDOWN, markdown),
                WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.LEGACY_METADATA, metadata)
            ))), markdown, metadata)
    }

    fun validate(manifestJson: String, markdown: ByteArray, metadata: ByteArray): Payload {
        val manifest = WorkspaceGroupProtocol.decode(manifestJson)
        require(manifest.generation == 1L && manifest.parentCommitSha256 == null) {
            "GROUP_UPDATE_CHAIN_NOT_SUPPORTED"
        }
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
        "protocolFormat" to EXECUTOR_FORMAT, "scope" to SCOPE,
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
