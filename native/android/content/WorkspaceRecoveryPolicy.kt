package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * SAF file-orphan inspection and immutable user-review evidence.
 * Never delete or overwrite a candidate; never promote recovered data to authority.
 */
internal object WorkspaceRecoveryPolicy {
    const val PAGE_SIZE = 24
    private const val FORMAT = "omniflow.workspace-recovery-review.v1"
    private val stage = Regex("data-r([1-9][0-9]*)-([0-9a-f]{64})\\.blob")
    private val sha = Regex("[0-9a-f]{64}")
    private val marker = Regex("review-([0-9a-f]{20})\\.json")
    enum class Kind { LINKED, ORPHAN_STAGE, PENDING_STAGE, INVALID_NAME, CONTENT_CHANGED, HEAD_CONFLICT }
    enum class Action { INSPECT_ONLY, RETRY_STAGE, PRESERVE_EVIDENCE }
    data class Candidate(val name: String, val observedHash: String?,
        val expectedHash: String?, val kind: Kind, val actions: Set<Action>)
    data class Review(val target: WorkspaceFileLedger.Target, val stageName: String,
        val observedHash: String, val headHash: String?, val stableHash: String?)
    data class ReviewFile(val name: String, val text: String)

    fun classify(target: WorkspaceFileLedger.Target, name: String, actual: String?,
        linkedNames: Set<String>, pending: Boolean, conflicted: Boolean): Candidate {
        target.validate()
        require(name.startsWith("data-")) { "NOT_STAGE_FILE" }
        val parts = stage.matchEntire(name)
            ?: return Candidate(name, actual, null, Kind.INVALID_NAME, setOf(Action.INSPECT_ONLY))
        val expected = parts.groupValues[2]
        val revision = parts.groupValues[1].toLongOrNull()
        if (actual == null || !sha.matches(actual) || actual != expected)
            return Candidate(name, actual, expected, Kind.CONTENT_CHANGED,
                setOf(Action.INSPECT_ONLY, Action.PRESERVE_EVIDENCE))
        if (conflicted) return Candidate(name, actual, expected, Kind.HEAD_CONFLICT,
            setOf(Action.INSPECT_ONLY, Action.PRESERVE_EVIDENCE))
        if (name in linkedNames) return Candidate(name, actual, expected,
            Kind.LINKED, setOf(Action.INSPECT_ONLY))
        val actions = if (revision == target.sourceRevision)
            setOf(Action.INSPECT_ONLY, Action.RETRY_STAGE, Action.PRESERVE_EVIDENCE)
        else setOf(Action.INSPECT_ONLY, Action.PRESERVE_EVIDENCE)
        return Candidate(name, actual, expected,
            if (pending && revision == target.sourceRevision) Kind.PENDING_STAGE
                else Kind.ORPHAN_STAGE, actions)
    }

    fun review(target: WorkspaceFileLedger.Target, candidate: Candidate,
        headHash: String?, stableHash: String?, confirmed: Boolean): Review {
        target.validate()
        require(confirmed) { "CONFIRMATION_REQUIRED" }
        require(Action.PRESERVE_EVIDENCE in candidate.actions) { "ACTION_UNAVAILABLE" }
        val digest = candidate.observedHash ?: throw IllegalArgumentException("UNVERIFIED_ORPHAN")
        require(sha.matches(digest) && (headHash == null || sha.matches(headHash)) &&
            (stableHash == null || sha.matches(stableHash))) { "BAD_REVIEW_DIGEST" }
        return Review(target, candidate.name, digest, headHash, stableHash)
    }

    private fun valid(r: Review) {
        r.target.validate()
        require(r.stageName.length in 1..120 && r.stageName.startsWith("data-") &&
            r.stageName.all { it.code in 33..126 } &&
            !r.stageName.contains("/") && !r.stageName.contains("..") &&
            sha.matches(r.observedHash) && (r.headHash == null || sha.matches(r.headHash)) &&
            (r.stableHash == null || sha.matches(r.stableHash))) { "INVALID_REVIEW" }
    }

    fun encode(r: Review): String {
        valid(r)
        val t = r.target
        fun q(s: String) = JSONObject.quote(s)
        return "{\"format\":\"" + FORMAT + "\"," +
            "\"module\":" + q(t.module) + ",\"nativeId\":" + q(t.nativeId) +
            ",\"logicalPath\":" + q(t.logicalPath) +
            ",\"sourceRevision\":" + t.sourceRevision +
            ",\"sourceHash\":" + q(t.sourceHash) +
            ",\"formatVersion\":" + q(t.formatVersion) +
            ",\"stageName\":" + q(r.stageName) +
            ",\"observedHash\":" + q(r.observedHash) +
            ",\"headHash\":" + (r.headHash?.let(::q) ?: "null") +
            ",\"stableHash\":" + (r.stableHash?.let(::q) ?: "null") +
            ",\"decision\":\"preserve_for_review\"}"
    }
    fun sha256(r: Review) = ContentContract.sha256(encode(r))
    fun name(r: Review) = "review-" + sha256(r).take(20) + ".json"

    fun decode(f: ReviewFile): Review {
        require(f.text.toByteArray(Charsets.UTF_8).size <= 4096) { "REVIEW_TOO_LARGE" }
        val o = try { JSONObject(f.text) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_REVIEW") }
        require(o.length() == 12 && o.optString("format") == FORMAT &&
            o.optString("decision") == "preserve_for_review" && marker.matches(f.name)) {
            "INVALID_REVIEW"
        }
        val r = try {
            val t = WorkspaceFileLedger.Target(o.getString("module"), o.getString("nativeId"),
                o.getString("logicalPath"), o.getLong("sourceRevision"),
                o.getString("sourceHash"), o.getString("formatVersion"))
            Review(t, o.getString("stageName"), o.getString("observedHash"),
                if (o.isNull("headHash")) null else o.getString("headHash"),
                if (o.isNull("stableHash")) null else o.getString("stableHash"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_REVIEW") }
        require(encode(r) == f.text && name(r) == f.name) { "INVALID_REVIEW" }
        return r
    }

    /** Deterministic page of names. Offset is valid only for the same inventory. */
    fun page(names: List<String>, offset: Int): Pair<List<String>, Int?> {
        require(offset >= 0 && names.size <= 2000) { "INVALID_PAGE" }
        val sorted = names.sorted()
        require(sorted.size == sorted.toSet().size && offset <= sorted.size) {
            "DUPLICATE_OR_INVALID_PAGE"
        }
        val end = (offset + PAGE_SIZE).coerceAtMost(sorted.size)
        return sorted.subList(offset, end) to (if (end < sorted.size) end else null)
    }
}
