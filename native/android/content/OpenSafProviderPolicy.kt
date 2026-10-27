package dev.omniflow.omniflow.content

/**
 * Conservative policy for a persisted SAF tree and an optional document.
 *
 * Document.COLUMN_FLAGS advertises individual operations; it does NOT promise
 * atomic rename, compare-and-swap, durable fsync, or isolation from another
 * editor. A create-capable tree is only a candidate for immutable create.
 * An existing stable, user-editable document is never safe to truncate based
 * on a previously observed SHA-256, even when write and rename flags are set.
 *
 * No Android IO here: callers supply the observed grant and document flags.
 */
internal object OpenSafProviderPolicy {
    data class Inspection(
        val persistedRead: Boolean,
        val persistedWrite: Boolean,
        val directoryCanCreate: Boolean,
        val targetWritable: Boolean? = null,
        val targetRenameable: Boolean? = null,
        val targetDeletable: Boolean? = null
    ) {
        fun immutableCreateState(): String = when {
            !persistedRead -> "permission_lost"
            !persistedWrite -> "read_only"
            !directoryCanCreate -> "unsupported"
            else -> "create_candidate"
        }

        /**
         * There is deliberately no ALLOW result. Rename/write flags cannot
         * prove that a conditional update of an existing file is safe.
         */
        fun stableReplacementError(): String = when {
            !persistedRead -> "PERMISSION_REVOKED"
            !persistedWrite || targetWritable == false -> "READ_ONLY"
            else -> "UNSAFE_REPLACE_UNSUPPORTED"
        }

        fun receipt(): Map<String, Any?> = mapOf(
            "state" to immutableCreateState(),
            "persistedRead" to persistedRead,
            "persistedWrite" to persistedWrite,
            "directoryCanCreate" to directoryCanCreate,
            "targetWritable" to targetWritable,
            "targetRenameable" to targetRenameable,
            "targetDeletable" to targetDeletable,
            "immutableCreateCandidate" to (immutableCreateState() == "create_candidate"),
            "stableReplaceSupported" to false,
            "stableReplaceError" to stableReplacementError(),
            "authority" to "none"
        )
    }
}
