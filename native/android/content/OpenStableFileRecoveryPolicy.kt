package dev.omniflow.omniflow.content

/**
 * Read-only reconciliation for a stable, externally editable legacy export.
 *
 * Neither document IDs nor last-modified timestamps are portable business
 * identities. A matching hash proves only that a *specific read* matches the
 * previous export; it never proves the Room source is current, that a provider
 * offers atomic CAS, or that an export has become an authoritative file.
 *
 * External snapshots are raw byte-for-byte copies; their filename contains
 * a full SHA-256 so they remain discoverable after loss of private prefs.
 */
internal object OpenStableFileRecoveryPolicy {
    private val uuidText =
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    private val uuid = Regex(uuidText)
    private val sha256 = Regex("[0-9a-f]{64}")
    private val externalName = Regex(
        "note-(" + uuidText + ")-external-([0-9a-f]{64})\\.(md|txt)"
    )

    data class Projection(
        val documentId: String,
        val displayName: String,
        val format: String,
        val revision: Long,
        val exportedSha256: String
    )

    data class Observed(
        val documentId: String,
        val displayName: String,
        val sha256: String?
    )

    enum class State {
        NOT_EXPORTED, UNTRACKED, PENDING_RECOVERY, AMBIGUOUS,
        FILE_MISSING, FILE_REPLACED, FILE_RENAMED,
        EXTERNAL_EDIT_CONFLICT, UNVERIFIED, MATCHING_EXPORT
    }

    data class Verdict(val state: State, val observedSha256: String?)

    fun snapshotName(itemId: String, format: String, contentSha256: String): String {
        require(uuid.matches(itemId) && sha256.matches(contentSha256)) {
            "INVALID_SNAPSHOT_IDENTITY"
        }
        val extension = when (format) {
            "markdown" -> "md"
            "plain" -> "txt"
            else -> throw IllegalArgumentException("INVALID_FORMAT")
        }
        return "note-" + itemId + "-external-" + contentSha256 + "." + extension
    }

    fun snapshotHash(itemId: String, name: String): String? {
        require(uuid.matches(itemId)) { "INVALID_ID" }
        val parts = externalName.matchEntire(name) ?: return null
        return if (parts.groupValues[1] == itemId) parts.groupValues[2] else null
    }

    fun snapshotPrefix(itemId: String): String {
        require(uuid.matches(itemId)) { "INVALID_ID" }
        return "note-" + itemId + "-external-"
    }

    fun reconcile(
        itemId: String,
        mapping: Projection?,
        files: List<Observed>,
        pending: Boolean
    ): Verdict {
        require(uuid.matches(itemId)) { "INVALID_ID" }
        if (mapping != null) {
            require(mapping.documentId.isNotBlank() &&
                mapping.displayName == OpenFileRevisionPolicy.noteFilename(itemId, mapping.format) &&
                mapping.revision > 0 &&
                sha256.matches(mapping.exportedSha256)) { "INVALID_PROJECTION" }
        }
        require(files.all {
            it.documentId.isNotBlank() && it.displayName.isNotBlank() &&
                (it.sha256 == null || sha256.matches(it.sha256))
        }) { "INVALID_OBSERVATION" }
        val stableNames = setOf(
            OpenFileRevisionPolicy.noteFilename(itemId, "markdown"),
            OpenFileRevisionPolicy.noteFilename(itemId, "plain")
        )
        val stable = files.filter { file ->
            stableNames.any { it.equals(file.displayName, ignoreCase = true) }
        }
        val duplicates = files.groupBy { it.displayName.lowercase(java.util.Locale.ROOT) }
            .any { (_, matches) -> matches.size > 1 }
        if (duplicates || stable.size > 1 && mapping == null) {
            return Verdict(State.AMBIGUOUS, null)
        }
        if (mapping == null) {
            return Verdict(when {
                pending -> State.PENDING_RECOVERY
                stable.isEmpty() -> State.NOT_EXPORTED
                else -> State.UNTRACKED
            }, stable.singleOrNull()?.sha256)
        }

        val byId = files.filter { it.documentId == mapping.documentId }
        if (byId.size > 1) return Verdict(State.AMBIGUOUS, null)
        if (byId.isEmpty()) {
            return Verdict(if (stable.isNotEmpty()) State.FILE_REPLACED
                else State.FILE_MISSING, stable.singleOrNull()?.sha256)
        }
        val tracked = byId.single()
        if (tracked.displayName != mapping.displayName) {
            return Verdict(State.FILE_RENAMED, tracked.sha256)
        }
        if (stable.any { it.documentId != tracked.documentId }) {
            return Verdict(State.AMBIGUOUS, tracked.sha256)
        }
        return Verdict(when {
            tracked.sha256 == null -> State.UNVERIFIED
            tracked.sha256 != mapping.exportedSha256 -> State.EXTERNAL_EDIT_CONFLICT
            pending -> State.PENDING_RECOVERY
            else -> State.MATCHING_EXPORT
        }, tracked.sha256)
    }
}
