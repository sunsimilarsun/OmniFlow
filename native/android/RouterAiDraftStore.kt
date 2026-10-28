package dev.omniflow.omniflow

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.text.ParsePosition
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal class RouterAiDraftFailure(val code: String) : IllegalStateException(code)

internal data class RouterAiDraftSnapshot(
    val requestId: String, val revision: Long, val state: String,
    val createdAt: String, val rawInput: String?, val failureCode: String? = null,
    val deliveredMessageId: String? = null,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "requestId" to requestId, "revision" to revision, "state" to state,
        "createdAt" to createdAt, "sourceScreen" to "router", "rawInput" to rawInput,
        "failureCode" to failureCode, "deliveredMessageId" to deliveredMessageId,
    )
}

/** Explicit-tap journal only. This does not initialize on Router/Home first draw.
 * The single JSON commit owns immutable input, CAS revisions and terminal IDs.
 * No eviction: unknown/retired identities must never become fresh requests.
 */
internal class RouterAiDraftStore(
    private val preferences: SharedPreferences,
    private val activeLimit: Int = 64,
    private val recordLimit: Int = 65_536,
) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(
        PREFERENCES, Context.MODE_PRIVATE))

    companion object {
        const val PREFERENCES = "omniflow_router_ai_drafts_v1"
        private const val KEY = "journal"
        private const val MAX_CHARS = 32 * 1024 * 1024
        private val lock = Any()
        private val identity = Regex("router-ai-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val messageIdentity = Regex("[A-Za-z0-9._:-]{1,100}")
        private val states = setOf("pending", "dispatchReserved", "deliveryUnknown", "acknowledged", "cancelled", "blocked")
        private val failures = setOf("offline", "missing_model", "missing_key", "timeout", "cancelled",
            "storage_failed", "transport_failed", "source_revoked", "unknown")
        // Intentionally process-local, never written to Intent/Bundle/preferences.
        private val freshPermits = mutableMapOf<String, Long>()
        fun validRequestId(value: String) = identity.matches(value)
        private fun reject(code: String): Nothing = throw RouterAiDraftFailure(code)
        private fun nowIso() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
    }

    init { require(activeLimit in 1..64 && recordLimit in activeLimit..65_536) }

    private fun validate(value: RouterAiDraftSnapshot) {
        val position = ParsePosition(0)
        val validDate = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
            .parse(value.createdAt, position) != null && position.index == value.createdAt.length
        if (!identity.matches(value.requestId) || value.revision < 1 || value.state !in states ||
            !validDate ||
            !Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z").matches(value.createdAt) ||
            (value.failureCode != null && value.failureCode !in failures) ||
            (value.deliveredMessageId != null && !messageIdentity.matches(value.deliveredMessageId)) ||
            (value.state == "acknowledged") != (value.deliveredMessageId != null)) reject("DRAFT_CORRUPT")
        val text = value.rawInput
        if (text == null) {
            if (value.state !in setOf("acknowledged", "cancelled")) reject("DRAFT_CORRUPT")
        } else if (text.isBlank() || text.length > 16_000 || text.contains('\u0000') ||
            value.state in setOf("acknowledged", "cancelled")) reject("DRAFT_CORRUPT")
    }

    private fun load(): LinkedHashMap<String, RouterAiDraftSnapshot> {
        val raw = preferences.getString(KEY, null) ?: return linkedMapOf()
        if (raw.length > MAX_CHARS) reject("DRAFT_CORRUPT")
        try {
            val root = JSONObject(raw)
            if (root.keys().asSequence().toSet() != setOf("schemaVersion", "drafts") ||
                root.get("schemaVersion") != 1) reject("DRAFT_CORRUPT")
            val rows = root.getJSONArray("drafts")
            if (rows.length() > recordLimit) reject("DRAFT_CAPACITY")
            val result = linkedMapOf<String, RouterAiDraftSnapshot>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.keys().asSequence().toSet() != setOf("requestId", "revision", "state", "createdAt",
                    "sourceScreen", "rawInput", "failureCode", "deliveredMessageId") ||
                    row.get("sourceScreen") != "router") reject("DRAFT_CORRUPT")
                fun required(key: String) = row.get(key) as? String ?: reject("DRAFT_CORRUPT")
                fun optional(key: String) = if (row.isNull(key)) null else required(key)
                val revision = row.get("revision")
                if (revision !is Int && revision !is Long) reject("DRAFT_CORRUPT")
                val draft = RouterAiDraftSnapshot(required("requestId"), (revision as Number).toLong(),
                    required("state"), required("createdAt"), optional("rawInput"),
                    optional("failureCode"), optional("deliveredMessageId"))
                validate(draft)
                if (result.put(draft.requestId, draft) != null) reject("DRAFT_CORRUPT")
            }
            if (result.values.count { it.rawInput != null } > activeLimit) reject("DRAFT_CAPACITY")
            return result
        } catch (error: RouterAiDraftFailure) { throw error }
        catch (_: Exception) { reject("DRAFT_CORRUPT") }
    }

    private fun save(values: Map<String, RouterAiDraftSnapshot>) {
        val rows = JSONArray()
        values.values.forEach { draft ->
            validate(draft)
            rows.put(JSONObject().apply {
                draft.toWire().forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
            })
        }
        val encoded = JSONObject().put("schemaVersion", 1).put("drafts", rows).toString()
        if (encoded.length > MAX_CHARS) reject("DRAFT_CAPACITY")
        if (!preferences.edit().putString(KEY, encoded).commit() || preferences.getString(KEY, null) != encoded)
            reject("DRAFT_WRITE_UNCERTAIN")
    }

    fun create(rawInput: String, supersedesRequestId: String? = null,
        grantAutomatic: Boolean = false): RouterAiDraftSnapshot = synchronized(lock) {
        if (rawInput.isBlank() || rawInput.length > 16_000 || rawInput.contains('\u0000')) reject("INVALID_DRAFT_INPUT")
        val rows = load()
        if (rows.size >= recordLimit) reject("DRAFT_CAPACITY")
        if (supersedesRequestId != null) {
            val prior = rows[supersedesRequestId] ?: reject("DRAFT_MISSING")
            // Editing an unattempted draft retires it in the SAME commit. An
            // uncertain attempted request retains its original evidence.
            if (prior.state == "pending" || prior.state == "blocked") {
                if (prior.revision == Long.MAX_VALUE) reject("DRAFT_REVISION_EXHAUSTED")
                rows[prior.requestId] = prior.copy(revision = prior.revision + 1,
                    state = "cancelled", rawInput = null, failureCode = "cancelled")
            }
        }
        if (rows.values.count { it.rawInput != null } >= activeLimit) reject("DRAFT_ACTIVE_LIMIT")
        val draft = RouterAiDraftSnapshot("router-ai-" + UUID.randomUUID(), 1, "pending", nowIso(), rawInput)
        if (rows.put(draft.requestId, draft) != null) reject("DRAFT_ID_CONFLICT")
        save(rows)
        if (supersedesRequestId != null) freshPermits.remove(supersedesRequestId)
        if (grantAutomatic) freshPermits[draft.requestId] = SystemClock.elapsedRealtime() + 30_000L
        draft
    }

    fun read(requestId: String): RouterAiDraftSnapshot? = synchronized(lock) {
        if (!identity.matches(requestId)) reject("INVALID_DRAFT_ID")
        load()[requestId]
    }

    /** All retained input, plus at most 16 recent terminal receipts. Older opaque
     * terminal IDs remain queryable and cannot be re-created or evicted. */
    fun list(): List<RouterAiDraftSnapshot> = synchronized(lock) {
        val rows = load().values.toList().asReversed()
        rows.filter { it.rawInput != null } + rows.filter { it.rawInput == null }.take(16)
    }

    fun takeFreshAutomaticPermit(requestId: String, originalInput: String?): Boolean = synchronized(lock) {
        val until = freshPermits.remove(requestId) ?: return@synchronized false
        if (SystemClock.elapsedRealtime() > until) return@synchronized false
        val draft = load()[requestId] ?: return@synchronized false
        draft.state == "pending" && draft.rawInput == originalInput
    }

    fun transition(requestId: String, expectedRevision: Long, state: String,
        failureCode: String? = null, deliveredMessageId: String? = null): RouterAiDraftSnapshot = synchronized(lock) {
        if (!identity.matches(requestId)) reject("INVALID_DRAFT_ID")
        val rows = load()
        val current = rows[requestId] ?: reject("DRAFT_MISSING")
        if (expectedRevision != current.revision) reject("DRAFT_REVISION_CONFLICT")
        if (current.revision == Long.MAX_VALUE) reject("DRAFT_REVISION_EXHAUSTED")
        val permitted = when (current.state) {
            "pending" -> setOf("dispatchReserved", "blocked", "cancelled")
            "blocked" -> setOf("cancelled")
            "dispatchReserved", "deliveryUnknown" -> setOf("deliveryUnknown", "acknowledged", "cancelled")
            else -> emptySet()
        }
        if (state !in permitted || (failureCode != null && failureCode !in failures) ||
            (state == "acknowledged") != (deliveredMessageId != null)) reject("DRAFT_TRANSITION_REJECTED")
        val next = current.copy(revision = current.revision + 1, state = state,
            rawInput = if (state == "acknowledged" || state == "cancelled") null else current.rawInput,
            failureCode = failureCode, deliveredMessageId = deliveredMessageId)
        validate(next)
        rows[requestId] = next
        save(rows)
        freshPermits.remove(requestId)
        next
    }
}
