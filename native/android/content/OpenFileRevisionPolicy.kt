package dev.omniflow.omniflow.content

/**
 * Pure, fail-closed policy for user-authoritative SAF documents.
 *
 * A document is not a cache of Room. No caller may overwrite a changed external
 * document without an explicit resolution. This policy intentionally contains
 * no Android I/O and cannot claim atomic compare-and-swap on a DocumentsProvider.
 */
internal object OpenFileRevisionPolicy {
    enum class Verdict {
        CREATE, UNCHANGED, WRITE_NEW_VERSION,
        EXTERNAL_EDIT_CONFLICT, REVISION_PAYLOAD_CONFLICT,
        STALE_REVISION, FORMAT_CHANGE_REQUIRED, FILE_CONFLICT
    }

    private val uuid = Regex(
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    )
    private val sha256 = Regex("[0-9a-f]{64}")

    /** Stable filenames, unaffected by a human-readable title or external rename. */
    fun noteFilename(itemId: String, format: String): String {
        require(uuid.matches(itemId)) { "INVALID_ID" }
        val extension = when (format) {
            "markdown" -> "md"
            "plain" -> "txt"
            else -> throw IllegalArgumentException("INVALID_FORMAT")
        }
        return "note-$itemId.$extension"
    }

    /** Inspect content before permitting an overwrite; never infer safety from mtime. */
    fun decide(
        existing: Boolean,
        destinationOccupied: Boolean,
        originalHash: String?,
        onDiskHash: String?,
        proposedHash: String,
        previousRevision: Long?,
        proposedRevision: Long,
        formatChanged: Boolean
    ): Verdict {
        require(sha256.matches(proposedHash)) { "INVALID_HASH" }
        require(proposedRevision > 0) { "INVALID_REVISION" }
        if (!existing) return if (destinationOccupied) Verdict.FILE_CONFLICT else Verdict.CREATE
        require(originalHash != null && sha256.matches(originalHash)) { "INVALID_BASE_HASH" }
        require(onDiskHash != null && sha256.matches(onDiskHash)) { "INVALID_DISK_HASH" }
        require(previousRevision != null && previousRevision > 0) { "INVALID_BASE_REVISION" }
        if (formatChanged) return Verdict.FORMAT_CHANGE_REQUIRED
        if (onDiskHash != originalHash) return Verdict.EXTERNAL_EDIT_CONFLICT
        if (proposedRevision < previousRevision) return Verdict.STALE_REVISION
        if (proposedRevision == previousRevision) {
            return if (proposedHash == originalHash) Verdict.UNCHANGED
                else Verdict.REVISION_PAYLOAD_CONFLICT
        }
        return Verdict.WRITE_NEW_VERSION
    }
}
