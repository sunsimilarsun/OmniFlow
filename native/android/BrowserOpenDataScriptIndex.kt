package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portable, user-visible B08 script index; NOT a new persistence engine.
 *
 * The legacy B08 Entry stores an opaque ID, effective metadata, raw script
 * source and enabled state independently. A .user.js file alone cannot
 * represent all four when B08's header exporter rewrites source or when two
 * titles produce the same filename. This index preserves the original ID and
 * raw code, but recovery ALWAYS creates a disabled B08 candidate.
 */
internal object BrowserOpenDataScriptIndex {
    const val PATH = "Browser/userscripts/index.json"
    const val SCHEMA = 1
    private const val MAX_INDEX_BYTES = 96 * 1024
    private val sha = Regex("[a-f0-9]{64}")

    data class Record(
        val nativeId: String,
        val portablePath: String,
        val portableSha256: String,
        val rawSourcePath: String?,
        val rawSourceSha256: String,
        val name: String,
        val version: String,
        val matches: List<String>,
        val excludes: List<String>,
        val runAt: String,
        /** Informational only: recovery ALWAYS disables the script. */
        val wasEnabledInLegacy: Boolean
    )
    data class Prepared(
        val record: Record?,
        val files: Map<String, String>,
        val error: String?
    )
    data class Inspection(
        val records: List<Record>,
        val disabledCandidates: List<BrowserUserScriptRules.Entry>,
        val errors: List<String>,
        val manifestSha256: String
    ) {
        val canRestoreAutomatically: Boolean get() = false
        /** B10 must still request per-script trust and site permission. */
        val canOfferReview: Boolean get() = errors.isEmpty() &&
            records.size == disabledCandidates.size
    }

    fun prepare(entry: BrowserUserScriptRules.Entry): Prepared {
        val path = BrowserOpenDataScripts.portablePath(entry.id)
            ?: return Prepared(null, emptyMap(), "INVALID_LEGACY_SCRIPT_ID")
        val exported = BrowserOpenDataScripts.export(entry)
        if (exported.blockedReason != null || exported.source == null ||
            exported.sha256 == null || exported.originalSourceSha256 == null)
            return Prepared(null, emptyMap(), exported.blockedReason ?: "EXPORT_FAILED")
        val originalPath = if (exported.sourceWasRewritten)
            BrowserOpenDataScripts.originalSourcePath(entry.id) else null
        if (exported.sourceWasRewritten && (originalPath == null ||
            exported.originalSource == null))
            return Prepared(null, emptyMap(), "RAW_SOURCE_SIDECAR_REQUIRED")

        val files = linkedMapOf(path to exported.source)
        if (originalPath != null) files[originalPath] = exported.originalSource!!
        val record = Record(
            nativeId = entry.id,
            portablePath = path,
            portableSha256 = exported.sha256,
            rawSourcePath = originalPath,
            rawSourceSha256 = exported.originalSourceSha256,
            name = entry.name,
            version = entry.version,
            matches = entry.matches.toList(),
            excludes = entry.excludes.toList(),
            runAt = entry.runAt,
            wasEnabledInLegacy = entry.enabled
        )
        return Prepared(record, files, null)
    }

    private fun valid(record: Record): Boolean {
        if (!BrowserOpenDataScripts.nativeIdValid(record.nativeId) ||
            BrowserOpenDataScripts.portablePath(record.nativeId) != record.portablePath ||
            !sha.matches(record.portableSha256) ||
            !sha.matches(record.rawSourceSha256)) return false
        val expectedRaw = BrowserOpenDataScripts.originalSourcePath(record.nativeId)
        if (record.rawSourcePath != null && record.rawSourcePath != expectedRaw) return false
        if (record.rawSourcePath == null &&
            record.portableSha256 != record.rawSourceSha256) return false
        if (record.name.isBlank() || record.name.length > 80 ||
            record.version.isBlank() || record.version.length > 32 ||
            record.matches.size !in 1..20 || record.excludes.size > 20 ||
            record.runAt !in setOf("document-start", "document-end", "document-idle"))
            return false
        if ((record.matches + record.excludes).any {
                it.length > 250 || BrowserUserScriptRules.compile(it) == null
            }) return false
        return true
    }

    fun encode(records: List<Record>): String {
        require(records.size <= BrowserUserScriptRules.MAX_SCRIPTS) { "TOO_MANY_SCRIPTS" }
        require(records.all(::valid)) { "INVALID_SCRIPT_INDEX_RECORD" }
        require(records.map { it.nativeId }.distinct().size == records.size) {
            "DUPLICATE_LEGACY_ID"
        }
        val items = JSONArray()
        records.forEach { record ->
            items.put(JSONObject()
                .put("nativeId", record.nativeId)
                .put("portablePath", record.portablePath)
                .put("portableSha256", record.portableSha256)
                .put("rawSourcePath", record.rawSourcePath ?: JSONObject.NULL)
                .put("rawSourceSha256", record.rawSourceSha256)
                .put("name", record.name).put("version", record.version)
                .put("matches", JSONArray(record.matches))
                .put("excludes", JSONArray(record.excludes))
                .put("runAt", record.runAt)
                .put("wasEnabledInLegacy", record.wasEnabledInLegacy))
        }
        val text = JSONObject().put("schema", SCHEMA).put("scripts", items).toString()
        require(text.toByteArray(StandardCharsets.UTF_8).size <= MAX_INDEX_BYTES) {
            "SCRIPT_INDEX_TOO_LARGE"
        }
        return text
    }

    /**
     * Reject partial snapshots: every referenced file must be supplied exactly
     * once, with verified hash and effective metadata. No filesystem access.
     */
    fun inspect(text: String, files: Map<String, String>): Inspection {
        val hash = BrowserOpenDataBookmarks.sha256(text)
        val errors = mutableListOf<String>()
        val records = mutableListOf<Record>()
        val candidates = mutableListOf<BrowserUserScriptRules.Entry>()
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_INDEX_BYTES)
            return Inspection(emptyList(), emptyList(), listOf("SCRIPT_INDEX_TOO_LARGE"), hash)
        if (!BrowserOpenDataFilters.noDuplicateKeys(text))
            return Inspection(emptyList(), emptyList(), listOf("DUPLICATE_OR_BAD_JSON"), hash)
        try {
            val root = JSONObject(text)
            require(root.keys().asSequence().toSet() == setOf("schema", "scripts") &&
                root.get("schema") is Number && root.getInt("schema") == SCHEMA) {
                "UNSUPPORTED_SCRIPT_INDEX"
            }
            val array = root.getJSONArray("scripts")
            require(array.length() <= BrowserUserScriptRules.MAX_SCRIPTS) {
                "TOO_MANY_SCRIPTS"
            }
            fun readStrings(obj: JSONObject, key: String): List<String> {
                val arr = obj.getJSONArray(key)
                require(arr.length() <= 20) { "TOO_MANY_PATTERNS" }
                return (0 until arr.length()).map { n ->
                    require(arr.get(n) is String) { "INVALID_PATTERN_TYPE" }
                    arr.getString(n)
                }
            }
            val keys = setOf("nativeId", "portablePath", "portableSha256",
                "rawSourcePath", "rawSourceSha256", "name", "version", "matches",
                "excludes", "runAt", "wasEnabledInLegacy")
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                require(obj.keys().asSequence().toSet() == keys &&
                    obj.get("nativeId") is String && obj.get("portablePath") is String &&
                    obj.get("portableSha256") is String &&
                    (obj.isNull("rawSourcePath") || obj.get("rawSourcePath") is String) &&
                    obj.get("rawSourceSha256") is String &&
                    obj.get("name") is String && obj.get("version") is String &&
                    obj.get("runAt") is String && obj.get("wasEnabledInLegacy") is Boolean) {
                    "INVALID_SCRIPT_INDEX_FIELDS"
                }
                val record = Record(
                    nativeId = obj.getString("nativeId"),
                    portablePath = obj.getString("portablePath"),
                    portableSha256 = obj.getString("portableSha256"),
                    rawSourcePath = if (obj.isNull("rawSourcePath")) null
                        else obj.getString("rawSourcePath"),
                    rawSourceSha256 = obj.getString("rawSourceSha256"),
                    name = obj.getString("name"),
                    version = obj.getString("version"),
                    matches = readStrings(obj, "matches"),
                    excludes = readStrings(obj, "excludes"),
                    runAt = obj.getString("runAt"),
                    wasEnabledInLegacy = obj.getBoolean("wasEnabledInLegacy")
                )
                require(valid(record)) { "INVALID_SCRIPT_INDEX_RECORD" }
                records.add(record)
            }
            require(records.map { it.nativeId }.distinct().size == records.size) {
                "DUPLICATE_SCRIPT_ID"
            }
            val expectedPaths = records.flatMap { record ->
                listOfNotNull(record.portablePath, record.rawSourcePath)
            }
            require(expectedPaths.distinct().size == expectedPaths.size) {
                "DUPLICATE_SCRIPT_PATH"
            }
            if (expectedPaths.toSet() != files.keys.toSet()) {
                errors.add("SCRIPT_FILE_SET_INCOMPLETE_OR_EXTRA")
            } else {
                var totalSourceBytes = 0L
                for (record in records) {
                    val portable = files[record.portablePath]
                    val original = record.rawSourcePath?.let { files[it] } ?: portable
                    if (portable == null || original == null) {
                        errors.add("SCRIPT_FILE_MISSING"); continue
                    }
                    if (BrowserOpenDataBookmarks.sha256(portable) != record.portableSha256 ||
                        BrowserOpenDataBookmarks.sha256(original) != record.rawSourceSha256) {
                        errors.add("SCRIPT_FILE_HASH_CONFLICT"); continue
                    }
                    val shown = BrowserOpenDataScripts.preview(portable,
                        portableId = record.nativeId)
                    val parsed = shown.candidate
                    if (shown.state != BrowserOpenDataScripts.ReviewState.PENDING_REVIEW ||
                        parsed == null || parsed.name != record.name ||
                        parsed.version != record.version ||
                        parsed.matches != record.matches ||
                        parsed.excludes != record.excludes ||
                        parsed.runAt != record.runAt) {
                        errors.add("SCRIPT_EFFECTIVE_METADATA_CONFLICT"); continue
                    }
                    val candidate = BrowserUserScriptRules.Entry(
                        id = record.nativeId, name = record.name,
                        version = record.version,
                        matches = record.matches, excludes = record.excludes,
                        runAt = record.runAt, source = original, enabled = false
                    )
                    if (BrowserUserScriptRules.validate(candidate) != null ||
                        BrowserUserScriptRules.compatibilityIssues(original).isNotEmpty()) {
                        errors.add("ORIGINAL_SOURCE_NO_LONGER_COMPATIBLE"); continue
                    }
                    totalSourceBytes += original.toByteArray(StandardCharsets.UTF_8).size
                    candidates.add(candidate)
                }
                if (totalSourceBytes > BrowserUserScriptRules.MAX_TOTAL_BYTES)
                    errors.add("SCRIPT_SOURCE_BUDGET_EXCEEDED")
            }
        } catch (error: Exception) {
            errors.add(error.message ?: "INVALID_SCRIPT_INDEX")
        }
        return Inspection(records, if (errors.isEmpty()) candidates else emptyList(),
            errors.distinct(), hash)
    }
}
