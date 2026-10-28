package dev.omniflow.omniflow

/**
 * S04 B1: conservative, side-effect-free full-snapshot comparison before the
 * S00 file writer is ever considered. This is NOT an import/merge engine.
 *
 * In particular an omitted row is NEVER a deletion instruction, a tombstone
 * cannot be resurrected by accident, and equal business revisions MUST NOT
 * silently win a conflict based on clocks or list position.
 */
internal data class PortableTodoReconcileFinding(
    val code: String,
    val nativeId: String? = null
)

internal data class PortableTodoReconcileReview(
    val code: String,
    val addedTaskIds: List<String>,
    val changedTaskIds: List<String>,
    val tombstonedTaskIds: List<String>,
    val findings: List<PortableTodoReconcileFinding>,
    val eligibleForS00Staging: Boolean,
    /** Only the real S00 receipt + frozen old writer can activate authority. */
    val authorityActivated: Boolean = false
)

internal object PortableTodoReconcile {
    private val hash = Regex("[a-f0-9]{64}")
    private const val MAX_DIAGNOSTICS = 100

    fun inspect(
        previous: PortableTodoSnapshot?,
        incoming: PortableTodoSnapshot,
        expectedHeadHash: String?,
        observedHeadHash: String?,
        grantState: String,
        /** Null means cross-domain references have NOT been audited by B10. */
        verifiedLinkedContentIds: Set<String>? = null
    ): PortableTodoReconcileReview {
        val issues = mutableListOf<PortableTodoReconcileFinding>()
        val added = mutableListOf<String>()
        val modified = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        fun flag(code: String, nativeId: String? = null) {
            if (issues.size < MAX_DIAGNOSTICS) {
                issues += PortableTodoReconcileFinding(code, nativeId)
            } else if (issues.lastOrNull()?.code != "MORE_ISSUES_TRUNCATED") {
                issues[MAX_DIAGNOSTICS - 1] =
                    PortableTodoReconcileFinding("MORE_ISSUES_TRUNCATED")
            }
        }
        fun validate(label: String, snapshot: PortableTodoSnapshot): Boolean = try {
            PortableTodoRules.validate(snapshot)
            true
        } catch (e: PortableTodoRejected) {
            flag(label + "_" + e.code)
            false
        }

        val goodIncoming = validate("INCOMING", incoming)
        val goodPrevious = previous == null || validate("EXISTING", previous)
        if (!goodIncoming || !goodPrevious) return PortableTodoReconcileReview(
            "REFUSED", added, modified, deleted, issues, false
        )
        if (!incoming.source.complete) flag("INCOMPLETE_INCOMING_SOURCE")
        for (task in incoming.tasks) {
            val link = task.linkedContentItemId ?: continue
            when {
                verifiedLinkedContentIds == null -> flag("CONTENT_RELATION_NOT_AUDITED", task.id)
                link !in verifiedLinkedContentIds -> flag("DANGLING_CONTENT_RELATION", task.id)
            }
        }
        if (previous != null && !previous.source.complete) flag("INCOMPLETE_EXISTING_SOURCE")
        if (grantState != "granted") {
            flag(when (grantState) {
                "permission_lost" -> "PERMISSION_LOST"
                "unsupported" -> "PROVIDER_UNSUPPORTED"
                "conflict" -> "PROVIDER_CONFLICT"
                else -> "GRANT_NOT_VERIFIED"
            })
        }
        if (expectedHeadHash != null && !hash.matches(expectedHeadHash))
            flag("INVALID_EXPECTED_HEAD")
        if (observedHeadHash != null && !hash.matches(observedHeadHash))
            flag("INVALID_OBSERVED_HEAD")
        when {
            previous == null && (expectedHeadHash != null || observedHeadHash != null) ->
                flag("UNEXPECTED_EXISTING_FILE")
            previous != null && (expectedHeadHash == null || observedHeadHash == null) ->
                flag("MISSING_EXISTING_HEAD")
            expectedHeadHash != observedHeadHash -> flag("HEAD_CHANGED_EXTERNALLY")
        }
        if (previous != null) {
            if (previous.source.origin != incoming.source.origin)
                flag("SOURCE_ORIGIN_CHANGED_REVIEW_REQUIRED")
            if (previous.snapshotId != incoming.snapshotId)
                flag("SNAPSHOT_ID_CHANGED")
            if (previous.source.revision == incoming.source.revision) {
                if (previous.source.sha256 != incoming.source.sha256)
                    flag("SAME_SOURCE_REVISION_DIFFERENT_HASH")
                if (previous.tasks != incoming.tasks || previous.lists != incoming.lists)
                    flag("UNCHANGED_SOURCE_REVISION_CHANGED_CONTENT")
            } else if (previous.source.sha256 == incoming.source.sha256 &&
                (previous.tasks != incoming.tasks || previous.lists != incoming.lists)) {
                flag("SOURCE_HASH_UNCHANGED_BUT_CONTENT_CHANGED")
            }

            val oldLists = previous.lists.associateBy { it.id }
            val newLists = incoming.lists.associateBy { it.id }
            for (list in previous.lists) {
                val newer = newLists[list.id]
                if (newer == null) flag("OMITTED_EXISTING_LIST", list.id)
                else if (newer != list) flag("LIST_CHANGED_WITHOUT_REVISION", list.id)
            }
            for (list in incoming.lists) {
                if (list.id !in oldLists) flag("NEW_LIST_REQUIRES_REVIEW", list.id)
            }

            val oldById = previous.tasks.associateBy { it.id }
            val incomingById = incoming.tasks.associateBy { it.id }
            for (task in previous.tasks) {
                val incomingTask = incomingById[task.id]
                if (incomingTask == null) {
                    flag("OMITTED_EXISTING_TASK", task.id)
                    continue
                }
                if (task == incomingTask) continue
                modified += task.id
                when {
                    task.deletedAt != null && incomingTask.deletedAt == null ->
                        flag("TOMBSTONE_RESURRECTION", task.id)
                    incomingTask.revision < task.revision ->
                        flag("STALE_TASK_REVISION", task.id)
                    incomingTask.revision == task.revision ->
                        flag("SAME_REVISION_DIVERGENT_TASK", task.id)
                }
                if (task.deletedAt == null && incomingTask.deletedAt != null)
                    deleted += task.id
            }
            for (task in incoming.tasks) {
                if (task.id !in oldById) added += task.id
            }
        } else {
            added += incoming.tasks.map { it.id }
            if (incoming.source.origin != "legacy_sqlite_v1") {
                flag("FIRST_IMPORT_SOURCE_REQUIRES_REVIEW")
            }
        }
        val eligible = issues.isEmpty()
        return PortableTodoReconcileReview(
            code = if (eligible) "CANDIDATE_FOR_S00_RECHECK" else "REFUSED",
            addedTaskIds = added, changedTaskIds = modified,
            tombstonedTaskIds = deleted, findings = issues,
            eligibleForS00Staging = eligible,
            authorityActivated = false
        )
    }
}
