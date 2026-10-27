package dev.omniflow.omniflow.content

/**
 * Pure, bounded inventory of portable committed note candidates.
 *
 * A listing is derived, not a new source-of-truth database. The cursor
 * includes a digest of all visible filenames; changes invalidate pagination.
 */
internal object OpenNoteCatalogPolicy {
    const val MAX_PAGE_SIZE = 10
    const val MAX_DIRECTORY_ENTRIES = 2000
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val cursorPattern = Regex("([0-9a-f]{64}):([0-9a-f-]{36})")

    data class Page(
        val ids: List<String>,
        val nextCursor: String?,
        val total: Int,
        val snapshotDigest: String
    )

    fun page(names: List<String>, cursor: String?, limit: Int,
             primary: Boolean = false): Page {
        require(limit in 1..MAX_PAGE_SIZE && names.size <= MAX_DIRECTORY_ENTRIES) {
            "INVALID_PAGE_OR_DIRECTORY_SIZE"
        }
        // Treat malformed commit-like filenames as an inventory error.
        val known = mutableSetOf<String>()
        for (name in names) {
            val id = if (primary) OpenNotePrimaryChain.noteIdFromMarker(name)
                else OpenNoteCommitChain.noteIdFromFileName(name)
            if (id != null) known += id
            else if (name.startsWith("note-") &&
                name.contains(if (primary) "-primary-" else "-commit-")) {
                throw IllegalArgumentException("MALFORMED_COMMIT_MARKER")
            }
        }
        val ids = known.sorted()
        val snapshot = ContentContract.sha256(names.sorted().joinToString("\u0000"))
        val start = if (cursor == null) 0 else {
            val parts = cursorPattern.matchEntire(cursor)?.groupValues
                ?: throw IllegalArgumentException("INVALID_CATALOG_CURSOR")
            val previousId = parts[2]
            if (parts[1] != snapshot || !uuid.matches(previousId)) {
                throw IllegalArgumentException("CATALOG_CHANGED")
            }
            val previousAt = ids.binarySearch(previousId)
            if (previousAt < 0) throw IllegalArgumentException("CATALOG_CHANGED")
            previousAt + 1
        }
        val batch = ids.drop(start).take(limit)
        val next = if (start + batch.size < ids.size && batch.isNotEmpty())
            "$snapshot:${batch.last()}" else null
        return Page(batch, next, ids.size, snapshot)
    }
}
