package dev.omniflow.media

import dev.omniflow.omniflow.MediaPortableJsonGuard
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small request receipt journal, not a download queue. DownloadIndex remains the task authority.
 * Contains hashed request keys/fingerprints and task IDs, never URLs or request headers.
 * Snapshot replacement must be durable before write returns; a failed write never earns an ACK.
 */
internal class MediaRequestLedger(private val storage: Storage, private val now: () -> Long = System::currentTimeMillis) {
    interface Storage { fun read(): String?; fun write(snapshot: String) }
    sealed class Claim {
        data class New(val attempt: Long) : Claim()
        data object Busy : Claim()
        data object Conflict : Claim()
        data class Replay(val receipt: MediaHandoffContract.Receipt) : Claim()
    }
    private data class Entry(val fingerprint: String, val createdAt: Long,
                             val status: String? = null, val taskId: String? = null, val reason: String? = null)
    private var loaded = false
    private val records = linkedMapOf<String, Entry>()
    private val inFlight = mutableMapOf<String, Long>()
    private var nextAttempt = 0L
    private val idPattern = Regex("[a-f0-9]{64}")

    @Synchronized fun begin(callerScope: String, request: MediaHandoffContract.Request): Claim {
        load()
        val key = key(callerScope, request.requestId)
        val fingerprint = request.fingerprint()
        records[key]?.let { old ->
            if (old.fingerprint != fingerprint) return Claim.Conflict
            if (old.status != null) return Claim.Replay(MediaHandoffContract.Receipt(
                request.requestId, "reused", old.taskId, old.reason))
            if (key in inFlight) return Claim.Busy
            // A pending journal from a dead process is retried against the authoritative
            // resource ID/DownloadIndex; it is not evidence of a completed enqueue.
            val attempt = ++nextAttempt
            inFlight[key] = attempt
            return Claim.New(attempt)
        }
        val timestamp = now().coerceAtLeast(0L)
        // A device clock correction must not expire a request whose engine callback is still
        // outstanding. Doing so would allow a second dispatch while the first still owns work.
        val next = LinkedHashMap(records.filter { (recordKey, entry) ->
            recordKey in inFlight || entry.createdAt >= timestamp - RETENTION_MS
        })
        check(next.size < MAX_ENTRIES) { "Receipt journal is full" }
        next[key] = Entry(fingerprint, timestamp)
        persist(next)
        val attempt = ++nextAttempt
        inFlight[key] = attempt
        return Claim.New(attempt)
    }

    @Synchronized fun complete(callerScope: String, request: MediaHandoffContract.Request,
                               claim: Claim.New, receipt: MediaHandoffContract.Receipt) {
        load()
        require(receipt.requestId == request.requestId && receipt.status in setOf("accepted", "reused"))
        require(receipt.taskId == null || idPattern.matches(receipt.taskId))
        require(receipt.reason == null || reasonPattern.matches(receipt.reason))
        val key = key(callerScope, request.requestId)
        check(inFlight[key] == claim.attempt) { "Request attempt no longer owns the reservation" }
        val entry = records[key] ?: error("Request was not reserved")
        check(entry.fingerprint == request.fingerprint())
        val next = LinkedHashMap(records)
        next[key] = entry.copy(status = receipt.status, taskId = receipt.taskId, reason = receipt.reason)
        persist(next)
        inFlight.remove(key)
    }

    /** No acceptance was committed; allow the same request to reconcile with DownloadIndex. */
    @Synchronized fun abandon(callerScope: String, requestId: String, claim: Claim.New) {
        val key = key(callerScope, requestId)
        if (inFlight[key] == claim.attempt) inFlight.remove(key)
    }

    private fun key(callerScope: String, requestId: String) = MediaHandoffContract.digest(callerScope + "\u0000" + requestId)

    private fun load() {
        if (loaded) return
        val raw = storage.read()
        val restored = linkedMapOf<String, Entry>()
        if (raw != null) {
            check(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            MediaPortableJsonGuard.rejectDuplicateKeys(raw)
            val root = JSONObject(raw)
            check(root.keys().asSequence().all { it in setOf("version", "entries") })
            val version = root.opt("version")
            check((version is Int || version is Long) && (version as Number).toLong() == 1L)
            val items = root.getJSONArray("entries")
            check(items.length() <= MAX_ENTRIES)
            repeat(items.length()) { index ->
                val row = items.getJSONObject(index)
                check(row.keys().asSequence().all { it in setOf("key", "fingerprint", "createdAt", "status", "taskId", "reason") })
                val key = row.opt("key") as? String ?: error("Invalid receipt key")
                val fingerprint = row.opt("fingerprint") as? String ?: error("Invalid receipt fingerprint")
                check(idPattern.matches(key) && idPattern.matches(fingerprint) && !restored.containsKey(key))
                fun optionalString(name: String): String? = if (!row.has(name)) null else
                    (row.opt(name) as? String ?: error("Invalid receipt field"))
                val status = optionalString("status")
                check(status == null || status in setOf("accepted", "reused"))
                val taskId = optionalString("taskId")
                check(taskId == null || idPattern.matches(taskId))
                val reason = optionalString("reason")
                check(reason == null || reasonPattern.matches(reason))
                check(status != null || (taskId == null && reason == null))
                val createdAt = row.opt("createdAt")
                check((createdAt is Int || createdAt is Long) && (createdAt as Number).toLong() >= 0L)
                restored[key] = Entry(fingerprint, (createdAt as Number).toLong(), status, taskId, reason)
            }
        }
        records.clear()
        records.putAll(restored)
        inFlight.keys.retainAll(restored.filterValues { it.status == null }.keys)
        loaded = true
    }

    private fun persist(next: Map<String, Entry>) {
        val rows = JSONArray()
        next.forEach { (key, entry) -> rows.put(JSONObject().put("key", key)
            .put("fingerprint", entry.fingerprint).put("createdAt", entry.createdAt).apply {
                entry.status?.let { put("status", it) }; entry.taskId?.let { put("taskId", it) }
                entry.reason?.let { put("reason", it) }
            }) }
        val snapshot = JSONObject().put("version", 1).put("entries", rows).toString()
        check(snapshot.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        try {
            storage.write(snapshot)
        } catch (failure: Throwable) {
            // AtomicFile may have committed before fsync/read-back reports a failure. The
            // durable file, not this old in-memory snapshot, must arbitrate the next attempt.
            // Otherwise a later write could erase an accepted receipt and dispatch it twice.
            loaded = false
            throw failure
        }
        records.clear(); records.putAll(next)
    }

    companion object {
        private val reasonPattern = Regex("[A-Z_]{1,64}")
        const val MAX_ENTRIES = 4096
        const val MAX_BYTES = 2 * 1024 * 1024
        const val RETENTION_MS = 30L * 24L * 60L * 60L * 1000L
    }
}
