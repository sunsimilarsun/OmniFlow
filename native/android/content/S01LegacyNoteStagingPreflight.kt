package dev.omniflow.omniflow.content

/** Domain-facing handoff to S00, NOT a SAF writer, authority head, or another store.
 * S00 alone must own provider permissions, path selection, immutable staging,
 * crash journal, readVerified, commitHead and provider-safe reconciliation. */
internal object S01LegacyNoteStagingPreflight {
    enum class ProviderAccess { READ_WRITE, READ_ONLY, PERMISSION_LOST, UNSUPPORTED }
    enum class Code {
        NOT_STAGED, READBACK_BYTES_MATCH, SOURCE_CHANGED, SOURCE_MISSING,
        SOURCE_INVALID, TOMBSTONED, PERMISSION_REVOKED, READ_ONLY,
        PROVIDER_UNSUPPORTED, INVALID_BUNDLE, PARTIAL_READBACK, TARGET_MOVED,
        TARGET_CONFLICT
    }
    class Artifact(val role: String, val sha256: String, sourceBytes: ByteArray) {
        private val content = sourceBytes.copyOf()
        val byteLength: Int get() = content.size
        /** Always provide a fresh byte array: callers cannot mutate our transfer payload. */
        val bytes: ByteArray get() = content.copyOf()
    }
    /** User authorization is out-of-band; this DTO is never automatically sent to SAF. */
    data class Transfer(
        val module: String, val nativeId: String,
        val sourceRevision: Long, val sourceHash: String,
        val fileFormat: String, val artifacts: List<Artifact>
    ) {
        /** Matches S00 WorkspaceFileLedger.Target: the shared module key is `b05`.
         * No portable provider documentId is generated here. */
        val logicalPath: String get() = "Notes/note-$nativeId.md"
        /** S00 currently stages ONE artifact per target. This pair is not yet a
         * supported atomic/verified unit; do not adopt it as a complete note. */
        val companionStagingSupported: Boolean get() = false
        /** Exact S00 v1 target fields for READ-ONLY inventory/reconcile/readback.
         * This is not a write authorization or a complete multi-artifact plan. */
        fun s00TargetForInspection(): Map<String, Any?> = mapOf(
            "module" to module, "nativeId" to nativeId,
            "logicalPath" to logicalPath,
            "sourceRevision" to sourceRevision, "sourceHash" to sourceHash,
            "formatVersion" to fileFormat
        )
    }
    /** S00 must explicitly assert that both paths/document identities are still the
     * ones selected at the start. A moved document may not silently be adopted. */
    data class Readback(val markdownBytes: ByteArray?, val supplementBytes: ByteArray?,
                        val locatorsMatch: Boolean)
    /** Digest of the full canonical audit manifest taken under one Room transaction.
     * This is a reproducible snapshot receipt, NOT a lock/CAS or live revision. */
    data class SnapshotWatermark(
        val module: String, val capturedAt: Long, val sourceCount: Int,
        val relationCount: Int, val auditManifestSha256: String
    )
    fun watermark(report: S01LegacyNoteAudit.Report): SnapshotWatermark =
        SnapshotWatermark("b05.note", report.capturedAt, report.sourceCount,
            report.relationCount, ContentContract.sha256(S01LegacyNoteAuditManifest.encode(report)))
    data class Decision(val code: Code, val canRequestStaging: Boolean) {
        val isActivated: Boolean get() = false
    }

    fun transfer(bundle: S01LegacyNoteContinuityCodec.Bundle): Transfer {
        require(!bundle.tombstone) { "TOMBSTONE_CANNOT_BE_STAGED" }
        val parsed = S01LegacyNoteContinuityCodec.decode(bundle.markdown, bundle.supplement)
        require(parsed.id == bundle.itemId && parsed.revision == bundle.sourceRevision &&
            S01LegacyNoteAudit.sourceFingerprint(parsed) == bundle.sourceHash &&
            bundle.markdownSha256 == ContentContract.sha256(bundle.markdown) &&
            bundle.supplementSha256 == ContentContract.sha256(bundle.supplement)) {
            "INVALID_TRANSFER_BUNDLE"
        }
        return Transfer("b05", bundle.itemId, bundle.sourceRevision, bundle.sourceHash,
            S01LegacyNoteContinuityCodec.MARKDOWN_FORMAT, listOf(
                Artifact("markdown", bundle.markdownSha256, bundle.markdown.toByteArray(Charsets.UTF_8)),
                Artifact("legacy_metadata", bundle.supplementSha256,
                    bundle.supplement.toByteArray(Charsets.UTF_8))
            ))
    }

    /** B1 byte-fidelity and source freshness precheck. No durable staging receipt is
     * generated: only S00 can prove actual Provider readback and journal state.
     * A same-revision changed incoming edge MUST invalidate the source hash.
     * Missing/changed destinations are never replaced or discarded. */
    fun check(
        bundle: S01LegacyNoteContinuityCodec.Bundle,
        latestSource: S01LegacyNoteAudit.Note?,
        access: ProviderAccess,
        readback: Readback? = null
    ): Decision {
        fun stop(code: Code) = Decision(code, false)
        when (access) {
            ProviderAccess.PERMISSION_LOST -> return stop(Code.PERMISSION_REVOKED)
            ProviderAccess.READ_ONLY -> return stop(Code.READ_ONLY)
            ProviderAccess.UNSUPPORTED -> return stop(Code.PROVIDER_UNSUPPORTED)
            ProviderAccess.READ_WRITE -> Unit
        }
        val current = latestSource ?: return stop(Code.SOURCE_MISSING)
        val sourceAudit = S01LegacyNoteAudit.inspect(current)
        if (sourceAudit.state == "conflict") return stop(Code.SOURCE_INVALID)
        if (sourceAudit.state == "tombstoned" || bundle.tombstone) return stop(Code.TOMBSTONED)
        if (current.id != bundle.itemId || current.revision != bundle.sourceRevision ||
            sourceAudit.sourceHash != bundle.sourceHash) return stop(Code.SOURCE_CHANGED)
        val canonical = try { transfer(bundle) } catch (_: IllegalArgumentException) {
            return stop(Code.INVALID_BUNDLE)
        }
        if (readback == null) return Decision(Code.NOT_STAGED, true)
        if (!readback.locatorsMatch) return stop(Code.TARGET_MOVED)
        val markdown = readback.markdownBytes
        val supplement = readback.supplementBytes
        if (markdown == null || supplement == null) return stop(Code.PARTIAL_READBACK)
        return if (markdown.contentEquals(canonical.artifacts[0].bytes) &&
            supplement.contentEquals(canonical.artifacts[1].bytes)) {
            stop(Code.READBACK_BYTES_MATCH)
        } else stop(Code.TARGET_CONFLICT)
    }
}
