package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * Immutable portable attestation for a byte-verified note.v2 candidate.
 * This is an integrity receipt only, NOT the writable source-of-truth head
 * or permission to execute any embedded source links / external actions.
 */
internal object OpenNoteAttestation {
    private const val FORMAT = "omniflow.note-attestation.v1"
    private val hash = Regex("[0-9a-f]{64}")
    data class Record(
        val itemId: String,
        val revision: Long,
        val candidateName: String,
        val candidateSha256: String,
        val bodySha256: String
    )

    fun fileName(record: Record): String {
        validate(record)
        return "note-${record.itemId}-attest-r${record.revision}-${record.candidateSha256.take(12)}.json"
    }

    private fun validate(r: Record) {
        require(r.revision > 0 && hash.matches(r.candidateSha256) &&
            hash.matches(r.bodySha256) &&
            OpenNoteMigrationPolicy.verifyName(r.itemId, r.revision,
                r.candidateSha256, r.candidateName)) { "INVALID_ATTESTATION" }
    }

    /** Stable order gives deterministic bytes and an exact retry receipt. */
    fun encode(r: Record): String {
        validate(r)
        return "{\"format\":\"$FORMAT\",\"itemId\":${JSONObject.quote(r.itemId)}," +
            "\"revision\":${r.revision},\"candidate\":${JSONObject.quote(r.candidateName)}," +
            "\"candidateSha256\":${JSONObject.quote(r.candidateSha256)}," +
            "\"bodySha256\":${JSONObject.quote(r.bodySha256)}}"
    }

    fun decode(text: String): Record {
        require(text.length <= 2048) { "INVALID_ATTESTATION" }
        val obj = try { JSONObject(text) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_ATTESTATION") }
        require(obj.length() == 6 && obj.optString("format") == FORMAT) {
            "INVALID_ATTESTATION"
        }
        val r = try {
            Record(
                itemId = obj.getString("itemId"),
                revision = obj.getLong("revision"),
                candidateName = obj.getString("candidate"),
                candidateSha256 = obj.getString("candidateSha256"),
                bodySha256 = obj.getString("bodySha256")
            )
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_ATTESTATION") }
        require(encode(r) == text) { "INVALID_ATTESTATION" }
        return r
    }
}
