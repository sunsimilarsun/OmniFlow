package dev.omniflow.omniflow.content

/**
 * A SHA-linked copy of the original exported Markdown body, captured while
 * the stable SAF export and Room source match the recorded export.
 *
 * Evidence for supervised comparison only: no signature, provider CAS,
 * primary file authority or permission to replace the stable document.
 */
internal object ExternalNoteBaselinePolicy {
    const val FORMAT = "omniflow.external-baseline.v1"
    const val MAX_BYTES = ContentContract.MAX_BODY_BYTES
    private const val UUID_TEXT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    private val identity = Regex(UUID_TEXT)
    private val sha = Regex("[0-9a-f]{64}")
    private val proofPattern = Regex(
        """\{"format":"omniflow.external-baseline.v1","itemId":"($UUID_TEXT)","exportedRevision":([1-9][0-9]*),"bodySha256":"([0-9a-f]{64})","byteLength":([1-9][0-9]*),"sourceFingerprintSha256":"([0-9a-f]{64})"}"""
    )

    data class Proof(
        val itemId: String,
        val exportedRevision: Long,
        val bodySha256: String,
        val byteLength: Int,
        val sourceFingerprintSha256: String
    )
    fun baseName(id: String, hash: String): String {
        require(identity.matches(id) && ContentContract.uuid(id) == id && sha.matches(hash)) {
            "EXTERNAL_BASE_IDENTITY"
        }
        return "note-$id-base-$hash.md"
    }
    fun proofName(id: String, hash: String): String =
        baseName(id, hash).removeSuffix(".md") + ".json"

    fun encode(proof: Proof): String {
        baseName(proof.itemId, proof.bodySha256)
        require(proof.exportedRevision > 0 && proof.byteLength in 1..MAX_BYTES &&
                sha.matches(proof.sourceFingerprintSha256)) { "EXTERNAL_BASE_INVALID_PROOF" }
        return "{\"format\":\"$FORMAT\",\"itemId\":\"${proof.itemId}\"," +
            "\"exportedRevision\":${proof.exportedRevision}," +
            "\"bodySha256\":\"${proof.bodySha256}\",\"byteLength\":${proof.byteLength}," +
            "\"sourceFingerprintSha256\":\"${proof.sourceFingerprintSha256}\"}"
    }

    fun decode(text: String): Proof {
        require(text.length <= 512) { "EXTERNAL_BASE_PROOF_TOO_LARGE" }
        val m = proofPattern.matchEntire(text)
            ?: throw IllegalArgumentException("EXTERNAL_BASE_INVALID_PROOF")
        val revision = m.groupValues[2].toLongOrNull()
            ?: throw IllegalArgumentException("EXTERNAL_BASE_INVALID_PROOF")
        val length = m.groupValues[4].toIntOrNull()
            ?: throw IllegalArgumentException("EXTERNAL_BASE_INVALID_PROOF")
        val proof = Proof(m.groupValues[1], revision, m.groupValues[3], length, m.groupValues[5])
        require(encode(proof) == text) { "EXTERNAL_BASE_NON_CANONICAL" }
        return proof
    }

    /** Only exact original bytes corresponding to the export mapping qualify. */
    fun verify(itemId: String, exportRevision: Long, exportHash: String,
        bytes: ByteArray, rawProof: String): Proof {
        val proof = decode(rawProof)
        require(itemId == proof.itemId && exportRevision == proof.exportedRevision &&
                exportHash == proof.bodySha256 && proof.byteLength == bytes.size &&
                WorkspaceGroupProtocol.bytesSha256(bytes) == exportHash) {
            "EXTERNAL_BASE_EVIDENCE_MISMATCH"
        }
        return proof
    }
}

/**
 * Bounded, human-facing line diffs BASE -> ROOM and BASE -> EXTERNAL.
 * Two independent comparisons, never a merge or non-overlap proof. Original
 * CRLF and exact bytes remain in the snapshots rather than these previews.
 */
internal object ExternalNoteThreeWayDiff {
    private const val MAX_CHARS = 12000
    private const val MAX_LINES = 100
    private const val MAX_HUNKS = 24
    private const val MAX_PER_HUNK = 8

    data class Hunk(val startLine: Int, val removed: List<String>, val added: List<String>)
    data class Differences(val hunks: List<Hunk>, val complete: Boolean)

    fun between(base: String, next: String): Differences {
        if (base.length > MAX_CHARS || next.length > MAX_CHARS) return Differences(emptyList(), false)
        val a = base.split('\n')
        val b = next.split('\n')
        if (a.size > MAX_LINES || b.size > MAX_LINES) return Differences(emptyList(), false)
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.lastIndex downTo 0) {
            for (j in b.lastIndex downTo 0) {
                dp[i][j] = if (a[i] == b[j]) 1 + dp[i + 1][j + 1]
                    else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val found = mutableListOf<Hunk>()
        var i = 0
        var j = 0
        var start = 0
        var removed = mutableListOf<String>()
        var added = mutableListOf<String>()
        var overflow = false
        fun flush() {
            if (removed.isEmpty() && added.isEmpty()) return
            if (removed.size > MAX_PER_HUNK || added.size > MAX_PER_HUNK) overflow = true
            found += Hunk(start + 1, removed.take(MAX_PER_HUNK), added.take(MAX_PER_HUNK))
            removed = mutableListOf()
            added = mutableListOf()
        }
        while (i < a.size || j < b.size) {
            if (i < a.size && j < b.size && a[i] == b[j]) {
                flush()
                i++
                j++
            } else {
                if (removed.isEmpty() && added.isEmpty()) start = i
                if (j < b.size && (i == a.size || dp[i][j + 1] >= dp[i + 1][j])) {
                    added += b[j++]
                } else {
                    removed += a[i++]
                }
            }
            if (found.size >= MAX_HUNKS) return Differences(found.take(MAX_HUNKS), false)
        }
        flush()
        return Differences(found.take(MAX_HUNKS), !overflow && found.size <= MAX_HUNKS)
    }

    fun wire(value: Differences): Map<String, Any?> = mapOf(
        "complete" to value.complete,
        "hunks" to value.hunks.map {
            mapOf("baseStartLine" to it.startLine, "removed" to it.removed, "added" to it.added)
        }
    )
}
