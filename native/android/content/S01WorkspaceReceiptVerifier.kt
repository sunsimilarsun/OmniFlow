package dev.omniflow.omniflow.content

/**
 * S01 read-only interpretation of S00 WorkspaceFilePort v1 receipts.
 *
 * This is NOT a replacement storage engine, a SAF caller, or an activation
 * authority. The published S00 v1 port observes ONE content artifact per
 * WorkspaceFileLedger.Target. A legacy NOTE additionally requires the exact
 * S01 metadata supplement, which has no durable grouped-artifact receipt yet.
 * Even an exact observed stable Markdown head therefore remains incomplete.
 *
 * Keep the input as a Map to compile on the existing S01 Draft branch until
 * the S00-owned WorkspaceFileLedger/WorkspaceFilePort merge is coordinated.
 */
internal object S01WorkspaceReceiptVerifier {
    enum class Code {
        NO_RECEIPT, INVALID_BUNDLE, UNSUPPORTED_PROTOCOL, SOURCE_MISSING, SOURCE_INVALID,
        SOURCE_CHANGED, TOMBSTONED, INVALID_RECEIPT, WRONG_TARGET,
        UNEXPECTED_AUTHORITY, PERMISSION_LOST, MISSING, PARTIAL,
        PROVIDER_CONFLICT, NOT_STAGED, STAGED_NOT_READBACK,
        MARKDOWN_CHANGED, MARKDOWN_OBSERVED_COMPANION_REQUIRED
    }

    data class Verdict(val code: Code, val providerError: String? = null,
                       val markdownReadbackMatched: Boolean = false) {
        /** Neither S00 observed head nor S01 in-memory sidecar can grant G3. */
        val legacyMetadataDurablyVerified: Boolean get() = false
        val canClaimFilePrimary: Boolean get() = false
        val canClaimFullMigration: Boolean get() = false
    }

    private val sha = Regex("[0-9a-f]{64}")
    private val safeError = Regex("[A-Z0-9_]{1,128}")
    // Duplicated constants only until B10 merges S00's interface onto this branch.
    // The values, not an unverified method name, are the frozen contract v1.
    private const val PORT_VERSION = 1L
    private const val PORT_FORMAT = "omniflow.workspace-port.v1"

    private fun integral(raw: Any?): Long? {
        val n = raw as? Number ?: return null
        val value = n.toLong()
        return if (n.toString() == value.toString() && value >= 0) value else null
    }

    /**
     * `receipt` is the exact untrusted Map from workspaceStageImmutable,
     * workspaceListSnapshot, workspaceReconcile or workspaceReadVerified.
     * Extra S00 observation keys are allowed; missing/malformed safety fields
     * or a different native identity are NEVER treated as success.
     */
    fun evaluate(bundle: S01LegacyNoteContinuityCodec.Bundle,
                 latestSource: S01LegacyNoteAudit.Note?,
                 receipt: Map<String, Any?>?): Verdict {
        fun result(code: Code, error: String? = null, matched: Boolean = false) =
            Verdict(code, error, matched)
        if (bundle.tombstone) return result(Code.TOMBSTONED)
        val transfer = try {
            S01LegacyNoteStagingPreflight.transfer(bundle)
        } catch (_: IllegalArgumentException) {
            return result(Code.INVALID_BUNDLE)
        } catch (_: IllegalStateException) {
            return result(Code.INVALID_BUNDLE)
        }
        val source = latestSource ?: return result(Code.SOURCE_MISSING)
        val current = try { S01LegacyNoteAudit.inspect(source) }
            catch (_: IllegalArgumentException) { return result(Code.SOURCE_INVALID) }
        if (current.state == "conflict") return result(Code.SOURCE_INVALID)
        if (current.state == "tombstoned") return result(Code.TOMBSTONED)
        if (current.id != transfer.nativeId || current.revision != transfer.sourceRevision ||
            current.sourceHash != transfer.sourceHash) return result(Code.SOURCE_CHANGED)

        val r = receipt ?: return result(Code.NO_RECEIPT)
        if (integral(r["protocolVersion"]) != PORT_VERSION ||
            r["protocolFormat"] != PORT_FORMAT) return result(Code.UNSUPPORTED_PROTOCOL)
        // The S00 port is `b05`, not the B1 audit format's `b05.note`.
        if (r["module"] != "b05" || r["nativeId"] != transfer.nativeId ||
            integral(r["sourceRevision"]) != transfer.sourceRevision ||
            r["sourceHash"] != transfer.sourceHash ||
            r["destinationLogicalPath"] != transfer.logicalPath ||
            r["fileFormatVersion"] != transfer.fileFormat) return result(Code.WRONG_TARGET)

        if (integral(r["checkedAt"]) == null) return result(Code.INVALID_RECEIPT)
        val error = when (val value = r["lastErrorCode"]) {
            null -> null
            is String -> value.takeIf(safeError::matches)
                ?: return result(Code.INVALID_RECEIPT)
            else -> return result(Code.INVALID_RECEIPT)
        }
        val head = r["headSha256"]
        if (head != null && (head !is String || !sha.matches(head))) {
            return result(Code.INVALID_RECEIPT)
        }
        val generation = if (r["generation"] == null) null else
            integral(r["generation"]) ?: return result(Code.INVALID_RECEIPT)
        if ((head == null) != (generation == null) ||
            (generation != null && generation !in 1..256)) return result(Code.INVALID_RECEIPT)
        val digest = r["destinationHash"]
        if (digest != null && (digest !is String || !sha.matches(digest))) {
            return result(Code.INVALID_RECEIPT)
        }
        // S00 v1 emits these truth-boundary fields; do not trust a guessed receipt.
        if (r["sourceRevisionChecked"] !is Boolean ||
            r["authorityActivated"] !is Boolean ||
            r["providerCasGuaranteed"] !is Boolean ||
            (r.containsKey("pendingRecovery") && r["pendingRecovery"] !is Boolean) ||
            (r.containsKey("fileObservationMatchesHead") &&
                r["fileObservationMatchesHead"] !is Boolean)) {
            return result(Code.INVALID_RECEIPT)
        }
        if (r["sourceRevisionChecked"] == true ||
            r["authorityActivated"] == true || r["providerCasGuaranteed"] == true ||
            r["authorityState"] == "file_primary" ||
            r["authorityState"] == "verified") {
            return result(Code.UNEXPECTED_AUTHORITY)
        }
        val state = r["authorityState"] as? String ?: return result(Code.INVALID_RECEIPT)
        if (state !in setOf("legacy_authority", "staged", "partial", "conflict",
                "missing", "permission_lost")) return result(Code.INVALID_RECEIPT)
        if (r["stableObservedSha256"] != null &&
            (r["stableObservedSha256"] !is String ||
                !sha.matches(r["stableObservedSha256"] as String))) {
            return result(Code.INVALID_RECEIPT)
        }
        if (error != null) return result(when (state) {
            "permission_lost" -> Code.PERMISSION_LOST
            "missing" -> Code.MISSING
            "partial" -> Code.PARTIAL
            else -> Code.PROVIDER_CONFLICT
        }, error)
        when (state) {
            "permission_lost" -> return result(Code.PERMISSION_LOST)
            "missing" -> return result(Code.MISSING)
            "partial" -> return result(Code.PARTIAL)
            "conflict" -> return result(Code.PROVIDER_CONFLICT)
            "legacy_authority" -> return result(Code.NOT_STAGED)
            "staged" -> Unit
            else -> return result(Code.INVALID_RECEIPT)
        }
        if (r["pendingRecovery"] == true) return result(Code.PARTIAL)
        // A staged receipt without a byte payload still carries evidence of its
        // target digest; reject a different digest before reporting mere progress.
        if (digest != null && digest != bundle.markdownSha256) {
            return result(Code.MARKDOWN_CHANGED)
        }
        val rawContent = r["content"]
        if (rawContent == null) return result(Code.STAGED_NOT_READBACK)
        if (rawContent !is ByteArray) return result(Code.INVALID_RECEIPT)
        if (rawContent.size > 6 * 1024 * 1024 || head == null ||
            r["fileObservationMatchesHead"] != true ||
            r["state"] != "observed_bytes") return result(Code.INVALID_RECEIPT)
        if (digest != bundle.markdownSha256 ||
            (r["stableObservedSha256"] != null &&
                r["stableObservedSha256"] != bundle.markdownSha256) ||
            !rawContent.contentEquals(transfer.artifacts.single { it.role == "markdown" }.bytes)) {
            return result(Code.MARKDOWN_CHANGED)
        }
        // IMPORTANT: this is one S00 observed content record, not a durable
        // two-artifact note.v2 + legacy_metadata unit. Never report verified.
        return result(Code.MARKDOWN_OBSERVED_COMPANION_REQUIRED, matched = true)
    }
}
