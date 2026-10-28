package dev.omniflow.omniflow.content

import org.json.JSONArray
import org.json.JSONObject

/** Deterministic audit *metadata* only; never a proof of file authority or a body backup. */
internal object S01LegacyNoteAuditManifest {
    private val keys = setOf("format", "module", "capturedAt", "schemaVersion",
        "snapshotAuthority", "counts", "records")
    private val countKeys = setOf("sourceCount", "eligibleCount", "stagedCount",
        "verifiedCount", "activatedCount", "skippedCount", "conflictCount",
        "tombstoneCount", "relationCount")
    private val entryKeys = setOf("id", "revision", "storedBodyHash", "computedBodyHash",
        "sourceHash", "state", "errorCode", "sourceLinkCount", "tagCount",
        "incomingCount", "outgoingCount", "fileReferenceCount")
    private val statuses = setOf("legacy_authority", "tombstoned", "conflict")
    private val sha = Regex("[0-9a-f]{64}")
    private fun q(s: String?): String = if (s == null) "null" else JSONObject.quote(s)

    /** Preserves counts and per-record fingerprints; deliberately excludes bodies,
     * exact sourceKeys/URLs, tags, secret-bearing attachment paths and local_id. */
    fun encode(report: S01LegacyNoteAudit.Report): String {
        require(report.format == S01LegacyNoteAudit.FORMAT && report.schemaVersion in setOf(3, 4) &&
            report.capturedAt >= 0 && report.sourceCount == report.entries.size &&
            report.entries.map { it.id }.distinct().size == report.entries.size &&
            report.entries.zipWithNext().all { (a, b) -> a.id < b.id } &&
            report.eligibleCount == report.entries.count { it.state == "legacy_authority" } &&
            report.conflictCount == report.entries.count { it.state == "conflict" } &&
            report.tombstoneCount == report.entries.count { it.state == "tombstoned" } &&
            report.skippedCount == report.tombstoneCount &&
            report.stagedCount == 0 && report.verifiedCount == 0 &&
            report.activatedCount == 0 && report.relationCount >= 0) { "INVALID_AUDIT_COUNTS" }
        report.entries.forEach { item ->
            require(item.state in statuses &&
                (item.state == "conflict") == (item.errorCode != null) &&
                (item.sourceHash == null || sha.matches(item.sourceHash)) &&
                (item.computedBodyHash == null || sha.matches(item.computedBodyHash)) &&
                (item.sourceHash == null || item.state != "conflict") &&
                listOf(item.sourceLinkCount, item.tagCount, item.incomingCount,
                    item.outgoingCount, item.fileReferenceCount).all { it >= 0 }) {
                "INVALID_AUDIT_RECORD"
            }
        }
        val counts = "{\"sourceCount\":${report.sourceCount},\"eligibleCount\":${report.eligibleCount}," +
            "\"stagedCount\":${report.stagedCount},\"verifiedCount\":${report.verifiedCount}," +
            "\"activatedCount\":${report.activatedCount},\"skippedCount\":${report.skippedCount}," +
            "\"conflictCount\":${report.conflictCount},\"tombstoneCount\":${report.tombstoneCount}," +
            "\"relationCount\":${report.relationCount}}"
        val records = report.entries.joinToString(",", "[", "]") { item ->
            "{\"id\":${q(item.id)},\"revision\":${item.revision}," +
                "\"storedBodyHash\":${q(item.storedBodyHash)}," +
                "\"computedBodyHash\":${q(item.computedBodyHash)}," +
                "\"sourceHash\":${q(item.sourceHash)},\"state\":${q(item.state)}," +
                "\"errorCode\":${q(item.errorCode)}," +
                "\"sourceLinkCount\":${item.sourceLinkCount},\"tagCount\":${item.tagCount}," +
                "\"incomingCount\":${item.incomingCount},\"outgoingCount\":${item.outgoingCount}," +
                "\"fileReferenceCount\":${item.fileReferenceCount}}"
        }
        return "{\"format\":${q(report.format)},\"module\":\"b05.note\"," +
            "\"capturedAt\":${report.capturedAt},\"schemaVersion\":${report.schemaVersion}," +
            "\"snapshotAuthority\":\"legacy_authority\",\"counts\":$counts,\"records\":$records}"
    }

    /** Canonical reread detects unknown/duplicate/reordered keys and spoofed counts.
     * Reopened audits are informational: staging must recapture fresh Room state. */
    fun decode(raw: String): S01LegacyNoteAudit.Report {
        require(raw.length <= 2 * 1024 * 1024) { "AUDIT_TOO_LARGE" }
        val root = try { JSONObject(raw) } catch (_: Exception) {
            throw IllegalArgumentException("INVALID_AUDIT_JSON")
        }
        fun shape(json: JSONObject, expected: Set<String>) {
            require(json.length() == expected.size && expected.all(json::has)) {
                "INVALID_AUDIT_FIELDS"
            }
        }
        fun number(json: JSONObject, key: String, allowNegative: Boolean = false): Long {
            val value = json.opt(key) as? Number ?: error("INVALID_AUDIT_NUMBER")
            val long = value.toLong()
            require((allowNegative || long >= 0) && value.toString() == long.toString()) { "INVALID_AUDIT_NUMBER" }
            return long
        }
        fun int(json: JSONObject, key: String): Int =
            number(json, key).also { require(it <= Int.MAX_VALUE) }.toInt()
        fun nullable(json: JSONObject, key: String): String? {
            val value = json.opt(key)
            if (value == JSONObject.NULL) return null
            return value as? String ?: error("INVALID_AUDIT_TEXT")
        }
        shape(root, keys)
        require(root.optString("format") == S01LegacyNoteAudit.FORMAT &&
            root.optString("module") == "b05.note" &&
            root.optString("snapshotAuthority") == "legacy_authority") {
            "UNSUPPORTED_AUDIT_FORMAT"
        }
        val counts = root.optJSONObject("counts") ?: error("INVALID_AUDIT_COUNTS")
        shape(counts, countKeys)
        val array = root.optJSONArray("records") ?: error("INVALID_AUDIT_RECORDS")
        require(array.length() <= 2000) { "AUDIT_TOO_LARGE" }
        val entries = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("INVALID_AUDIT_RECORD")
            shape(item, entryKeys)
            S01LegacyNoteAudit.Entry(
                item.getString("id"), number(item, "revision", allowNegative = true),
                item.getString("storedBodyHash"), nullable(item, "computedBodyHash"),
                nullable(item, "sourceHash"), item.getString("state"),
                nullable(item, "errorCode"), int(item, "sourceLinkCount"),
                int(item, "tagCount"), int(item, "incomingCount"),
                int(item, "outgoingCount"), int(item, "fileReferenceCount")
            )
        }
        val report = S01LegacyNoteAudit.Report(
            root.getString("format"), number(root, "capturedAt"), int(root, "schemaVersion"),
            int(counts, "sourceCount"), int(counts, "eligibleCount"),
            int(counts, "stagedCount"), int(counts, "verifiedCount"),
            int(counts, "activatedCount"), int(counts, "skippedCount"),
            int(counts, "conflictCount"), int(counts, "tombstoneCount"),
            int(counts, "relationCount"), entries)
        require(encode(report) == raw) { "NON_CANONICAL_AUDIT" }
        return report
    }
}
