package dev.omniflow.omniflow.content

/**
 * Append-only, per-record archive windows. Segment 1 is the existing record
 * directory (legacy compatible); generations 257+ go under Archive/seg-0002,
 * .../seg-0064. Older bytes and markers are NEVER moved, deleted or rewritten.
 *
 * Segments are not backups: every read verifies the SHA-linked chain from
 * generation one. No timestamp, private preference or filename-only tip.
 */
internal object WorkspaceHistorySegments {
    const val WINDOW = 256
    const val MAX_SEGMENTS = 64
    const val MAX_GENERATIONS = WINDOW * MAX_SEGMENTS
    const val ARCHIVE_FOLDER = "Archive"
    private val namePattern = Regex("seg-([0-9]{4})")

    fun index(generation: Long): Int {
        require(generation in 1L..MAX_GENERATIONS.toLong()) { "ARCHIVE_CAPACITY_LIMIT" }
        return ((generation - 1L) / WINDOW + 1).toInt()
    }

    fun range(segment: Int): LongRange {
        require(segment in 1..MAX_SEGMENTS) { "ARCHIVE_CAPACITY_LIMIT" }
        val start = (segment - 1L) * WINDOW + 1L
        return start..(start + WINDOW - 1L)
    }

    fun name(segment: Int): String {
        require(segment in 2..MAX_SEGMENTS) { "ARCHIVE_CAPACITY_LIMIT" }
        return "seg-" + segment.toString().padStart(4, '0')
    }

    fun parse(name: String): Int? {
        val value = namePattern.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return if (value in 2..MAX_SEGMENTS && name(value) == name) value else null
    }

    fun validateLayout(names: List<String>): List<Int> {
        require(names.size <= MAX_SEGMENTS - 1) { "ARCHIVE_CAPACITY_LIMIT" }
        require(names.toSet().size == names.size) { "ARCHIVE_DUPLICATE_SEGMENT" }
        val numbers = names.map {
            parse(it) ?: throw IllegalArgumentException("ARCHIVE_UNKNOWN_SEGMENT")
        }.sorted()
        require(numbers == (2..(numbers.lastOrNull() ?: 1)).toList()) {
            "ARCHIVE_SEGMENT_GAP"
        }
        return numbers
    }

    /** Verify one segment against its predecessor. A later segment requires
     * the preceding window to be full; no gaps, forks or duplicated heads. */
    fun resolve(
        target: WorkspaceFileLedger.Target,
        previous: WorkspaceFileLedger.Head?,
        segment: Int,
        records: List<WorkspaceFileLedger.FileRecord>
    ): WorkspaceFileLedger.Head? {
        val bounds = range(segment)
        require(records.size <= WINDOW) { "ARCHIVE_WINDOW_OVERFLOW" }
        if (segment == 1) {
            require(previous == null) { "ARCHIVE_FIRST_SEGMENT_PARENT" }
        } else {
            require(previous?.entry?.generation == bounds.first - 1L) {
                "ARCHIVE_PARENT_NOT_COMPLETE"
            }
        }
        var tip = previous
        for (head in records.map(WorkspaceFileLedger::decode)
            .sortedBy { it.entry.generation }) {
            require(head.entry.generation in bounds &&
                head.entry.module == target.module &&
                head.entry.nativeId == target.nativeId &&
                head.entry.logicalPath == target.logicalPath &&
                head.entry.generation == (tip?.entry?.generation ?: 0L) + 1L &&
                head.entry.parentCommitSha256 == tip?.sha256 &&
                (tip == null || head.entry.sourceRevision > tip.entry.sourceRevision)) {
                "ARCHIVE_HEAD_CHAIN_CONFLICT"
            }
            tip = head
        }
        return tip
    }
}
