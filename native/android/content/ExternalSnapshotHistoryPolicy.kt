package dev.omniflow.omniflow.content

import java.util.Locale

/**
 * Read-only, filename-derived history. A page cursor is bound to the complete
 * ordered name inventory, never prefs, modified time or a mutable page number.
 * Page reads verify actual bytes separately; this policy does not confer
 * authority, physically move or delete any version.
 */
internal object ExternalSnapshotHistoryPolicy {
    const val FORMAT = "omniflow.external-snapshot-history.v1"
    const val MAX_PAGE_SIZE = 16
    const val MAX_DIRECTORY_ENTRIES = 2000
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val sha = Regex("[0-9a-f]{64}")
    private val cursorShape = Regex("([0-9a-f]{64}):([1-9][0-9]{0,3})")

    data class Page(
        val names: List<String>,
        val total: Int,
        val nextCursor: String?,
        val digest: String,
        val hasMore: Boolean
    )

    fun page(itemId: String, names: List<String>, cursor: String?, limit: Int): Page {
        require(uuid.matches(itemId) && ContentContract.uuid(itemId) == itemId) {
            "SNAPSHOT_HISTORY_IDENTITY"
        }
        require(limit in 1..MAX_PAGE_SIZE &&
            names.size <= MAX_DIRECTORY_ENTRIES) { "SNAPSHOT_HISTORY_LIMIT" }
        val prefix = OpenStableFileRecoveryPolicy.snapshotPrefix(itemId)
        require(names.all { it.startsWith(prefix) }) { "SNAPSHOT_HISTORY_MIXED_ENTITY" }
        val normalized = names.map { it.lowercase(Locale.ROOT) }
        require(normalized.toSet().size == normalized.size) { "SNAPSHOT_HISTORY_DUPLICATE" }
        // A malformed matching name is intentionally inventoried but NEVER
        // eligible for snapshot adoption or recovery; UI marks invalid_name.
        val sorted = names.sorted()
        val digest = ContentContract.sha256(sorted.joinToString("\u0000"))
        val start = if (cursor == null) 0 else {
            val m = cursorShape.matchEntire(cursor)
                ?: throw IllegalArgumentException("SNAPSHOT_CURSOR_INVALID")
            if (m.groupValues[1] != digest)
                throw IllegalArgumentException("SNAPSHOT_HISTORY_CHANGED")
            val offset = m.groupValues[2].toIntOrNull()
                ?: throw IllegalArgumentException("SNAPSHOT_CURSOR_INVALID")
            require(offset in 1 until sorted.size) { "SNAPSHOT_CURSOR_INVALID" }
            offset
        }
        val selected = sorted.drop(start).take(limit)
        val next = start + selected.size
        val more = next < sorted.size
        return Page(selected, sorted.size, if (more) "$digest:$next" else null, digest, more)
    }

    /**
     * User-visible, isolated proof-last evidence. This is neither an identity
     * mapping nor a signed restore receipt. Incomplete members are retained
     * as raw files; a retry may NEVER truncate them.
     */
    const val EVIDENCE_FORMAT = "omniflow.external-snapshot-evidence.v1"
    enum class Kind { DAMAGED, RECONSTRUCTED, REPLICA }
    data class Evidence(
        val kind: Kind, val itemId: String,
        val expectedSha256: String, val observedSha256: String, val bytes: Int
    )

    fun folderParts(itemId: String, expectedHash: String): List<String> {
        require(uuid.matches(itemId) && ContentContract.uuid(itemId) == itemId &&
            sha.matches(expectedHash)) { "SNAPSHOT_EVIDENCE_IDENTITY" }
        return listOf("ExternalRecovery", itemId, expectedHash)
    }
    fun contentName(kind: Kind, hash: String): String {
        require(sha.matches(hash)) { "SNAPSHOT_EVIDENCE_HASH" }
        return when (kind) {
            Kind.DAMAGED -> "damaged-$hash.bin"
            Kind.RECONSTRUCTED -> "reconstructed-$hash.md"
            Kind.REPLICA -> "replica-$hash.md"
        }
    }
    fun receiptName(kind: Kind, hash: String): String =
        contentName(kind, hash).substringBeforeLast('.') + ".json"

    fun proof(e: Evidence): String {
        folderParts(e.itemId, e.expectedSha256)
        require(sha.matches(e.observedSha256) && e.bytes >= 0 &&
            e.bytes <= ContentContract.MAX_BODY_BYTES) { "SNAPSHOT_EVIDENCE_PROOF" }
        require(e.kind != Kind.DAMAGED || e.observedSha256 != e.expectedSha256) {
            "SNAPSHOT_EVIDENCE_NOT_DAMAGED"
        }
        require(e.kind == Kind.DAMAGED ||
            e.observedSha256 == e.expectedSha256) {
            "SNAPSHOT_EVIDENCE_RECOVERY_MISMATCH"
        }
        // Fixed-order fields; no arbitrary provider-supplied strings.
        return "{\"format\":\"$EVIDENCE_FORMAT\",\"kind\":\"${e.kind.name.lowercase(Locale.ROOT)}\"," +
            "\"itemId\":\"${e.itemId}\",\"expectedSha256\":\"${e.expectedSha256}\"," +
            "\"observedSha256\":\"${e.observedSha256}\",\"byteLength\":${e.bytes}}"
    }
}
