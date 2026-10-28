package dev.omniflow.omniflow.content

/**
 * B10 D1b candidate history. Reads must come from the actual verified SAF members,
 * not prefs, directory mtime, an untrusted caller manifest or an assumed newest file.
 *
 * This intentionally does not activate a file-primary note, overwrite stable .md,
 * establish cross-process CAS or silently prune old versions.
 */
internal object WorkspaceGroupHistory {
    const val MAX_COMMITS = 256
    enum class Decision { NEW_CANDIDATE, IDENTICAL_RETRY }

    fun tip(entity: WorkspaceGroupProtocol.Entity,
            observed: List<WorkspaceGroupProtocol.Manifest>): WorkspaceGroupProtocol.Manifest? {
        WorkspaceGroupProtocol.validateEntity(entity)
        require(observed.size <= MAX_COMMITS) { "GROUP_HISTORY_LIMIT" }
        var previous: WorkspaceGroupProtocol.Manifest? = null
        observed.sortedBy { it.generation }.forEachIndexed { index, current ->
            WorkspaceGroupProtocol.validate(current)
            require(current.entity == entity) { "GROUP_HISTORY_ENTITY_MISMATCH" }
            require(current.generation == index.toLong() + 1L) { "GROUP_HISTORY_FORK_OR_GAP" }
            WorkspaceGroupProtocol.checkParent(current, previous)
            previous = current
        }
        return previous
    }

    fun inspectWrite(candidate: WorkspaceGroupProtocol.Manifest,
            observed: List<WorkspaceGroupProtocol.Manifest>): Decision {
        WorkspaceGroupProtocol.validate(candidate)
        val latest = tip(candidate.entity, observed)
        val commit = WorkspaceGroupProtocol.commitSha256(candidate)
        if (observed.any { WorkspaceGroupProtocol.commitSha256(it) == commit })
            return Decision.IDENTICAL_RETRY
        require(observed.size < MAX_COMMITS) { "GROUP_HISTORY_LIMIT" }
        if (latest != null && candidate.generation <= latest.generation)
            throw IllegalArgumentException("GROUP_CHILD_FORK")
        WorkspaceGroupProtocol.checkParent(candidate, latest)
        return Decision.NEW_CANDIDATE
    }
}
