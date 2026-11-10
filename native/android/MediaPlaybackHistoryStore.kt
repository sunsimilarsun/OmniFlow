package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Bounded recent playback and SAF references, independent of the DownloadIndex.
 * URL query strings are private: never logged/exported/backed up. All file I/O
 * runs on a worker, including the first read. A record does not promise that a
 * document provider will keep its URI readable; every playback rechecks it.
 */
internal object MediaPlaybackHistoryStore {
    private const val RECENT_ITEMS = 100
    // Safety bounds reject oversized/corrupt storage; never prune old records
    // just because a single page displays only a small subset of the library.
    private const val MAX_ITEMS = 20_000
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val COMPACT_AFTER_IDS = 64
    private const val MAX_DELTA_BYTES = 4 * 1024 * 1024
    private val io = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-media-history").apply { isDaemon = true }
    }
    private val lastQueued = HashMap<String, Long>()
    data class Entry(
        val item: MediaPlaylistStore.Item,
        val positionMs: Long,
        val durationMs: Long,
        val updatedAt: Long,
        val persistedGrant: Boolean,
    )
    private data class Delta(val upserts: Map<String, Entry> = emptyMap(), val removed: Set<String> = emptySet())
    private data class Snapshot(val key: String, val stamp: List<Long>, val base: Map<String, Entry>,
                                val delta: Delta, val entries: Map<String, Entry>)
    private var cached: Snapshot? = null

    fun record(context: Context, item: MediaPlaylistStore.Item, positionMs: Long,
               durationMs: Long, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lastQueued) {
            if (!force && now - (lastQueued[item.id] ?: -6000L) < 5000L) return
            lastQueued[item.id] = now
            while (lastQueued.size > RECENT_ITEMS * 2) lastQueued.remove(lastQueued.keys.first())
        }
        val app = context.applicationContext
        io.execute {
            runCatching {
                val persisted = item.isLocal() && app.contentResolver.persistedUriPermissions.any {
                    it.isReadPermission && it.uri == Uri.parse(item.url)
                }
                val next = Entry(item, positionMs.coerceAtLeast(0), durationMs, System.currentTimeMillis(), persisted)
                synchronized(this) {
                    val before = snapshot(app)
                    val delta = Delta(before.delta.upserts + (item.id to next), before.delta.removed - item.id)
                    commitDelta(app, before, delta)
                }
            }
        }
    }

    /** Worker only; no library scanning and no engine initialization. */
    fun recent(context: Context): List<Entry> = runCatching { all(context).take(RECENT_ITEMS) }.getOrElse { emptyList() }

    /** Worker only. Fail rather than overwriting unreadable history with an empty list. */
    @Synchronized
    fun all(context: Context): List<Entry> = snapshot(context).entries.values
        .sortedWith(compareByDescending<Entry> { it.updatedAt }.thenBy { it.item.id })

    /** Called under this object's monitor on a worker. Metadata changes invalidate both layers. */
    private fun snapshot(context: Context): Snapshot {
        val key = store(context).baseFile.absolutePath
        val stamp = fingerprint(context)
        cached?.takeIf { it.key == key && it.stamp == stamp }?.let { return it }
        cached = null
        val base = read(store(context), MAX_BYTES)?.let { root ->
            require(root.optInt("version") == 1) { "HISTORY_VERSION_UNSUPPORTED" }
            parseEntries(root.getJSONArray("items"))
        }.orEmpty()
        val delta = read(deltaStore(context), MAX_DELTA_BYTES)?.let { root ->
            require(root.optInt("version") == 1) { "HISTORY_VERSION_UNSUPPORTED" }
            val removed = root.getJSONArray("removed")
            require(removed.length() <= MAX_ITEMS) { "HISTORY_TOO_LARGE" }
            val ids = (0 until removed.length()).map { removed.getString(it).also { id ->
                require(id.matches(Regex("[a-f0-9]{64}"))) { "HISTORY_ID_INVALID" }
            } }.toSet()
            Delta(parseEntries(root.getJSONArray("items")), ids)
        } ?: Delta()
        return makeSnapshot(context, base, delta).also { cached = it }
    }

    private fun makeSnapshot(context: Context, base: Map<String, Entry>, delta: Delta): Snapshot {
        require(delta.upserts.keys.none { it in delta.removed }) { "HISTORY_DELTA_INVALID" }
        val merged = (base - delta.removed) + delta.upserts
        require(merged.size <= MAX_ITEMS) { "HISTORY_TOO_LARGE" }
        return Snapshot(store(context).baseFile.absolutePath, fingerprint(context), base, delta, merged)
    }

    private fun fingerprint(context: Context): List<Long> = listOf(store(context).baseFile, deltaStore(context).baseFile)
        .flatMap { file -> listOf(file, File(file.path + ".bak"), File(file.path + ".new")) }
        .flatMap { file -> listOf(if (file.exists()) 1L else 0L, file.length(), file.lastModified()) }

    private fun read(file: AtomicFile, maximum: Int): JSONObject? = readBytes(file, maximum)?.let {
        JSONObject(it.toString(Charsets.UTF_8))
    }

    private fun readBytes(file: AtomicFile, maximum: Int): ByteArray? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        return file.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                require(output.size() + count <= maximum) { "HISTORY_TOO_LARGE" }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
    }

    private fun parseEntries(entries: JSONArray): Map<String, Entry> {
        require(entries.length() <= MAX_ITEMS) { "HISTORY_TOO_LARGE" }
        val parsed = (0 until entries.length()).map { index ->
            val obj = entries.getJSONObject(index)
            val item = MediaPlaylistStore.item(obj.optString("url"), obj.optString("kind"),
                obj.optString("title"), mapOf("Referer" to obj.optString("referer"),
                    "User-Agent" to obj.optString("userAgent"))) ?: error("HISTORY_ITEM_INVALID")
            require(item.id == obj.optString("id")) { "HISTORY_ID_MISMATCH" }
            Entry(item, obj.optLong("positionMs").coerceAtLeast(0), obj.optLong("durationMs", -1),
                obj.optLong("updatedAt"), obj.optBoolean("persistedGrant"))
        }
        require(parsed.map { it.item.id }.toSet().size == parsed.size) { "HISTORY_DUPLICATE_ID" }
        return parsed.associateBy { it.item.id }
    }

    @Synchronized
    fun position(context: Context, id: String): Long = runCatching { snapshot(context).entries[id] }.getOrNull()
        ?.let { MediaLocalSourcePolicy.resumePosition(it.positionMs, it.durationMs) } ?: 0L

    fun forget(context: Context, id: String, done: () -> Unit) {
        forgetMany(context, setOf(id)) { done() }
    }

    fun forgetMany(context: Context, ids: Set<String>, done: (Result<Int>) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val result = runCatching { synchronized(this) {
                val before = snapshot(app)
                val matched = ids.intersect(before.entries.keys)
                if (matched.isNotEmpty()) commitDelta(app, before,
                    Delta(before.delta.upserts - matched, before.delta.removed + matched))
                matched.size
            } }
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(result) }
        }
    }

    private fun store(context: Context): AtomicFile =
        AtomicFile(File(context.noBackupFilesDir, "media_playback_history_v1.json"))
    private fun deltaStore(context: Context): AtomicFile =
        AtomicFile(File(context.noBackupFilesDir, "media_playback_history_delta_v1.json"))

    private fun entriesJson(entries: Collection<Entry>): JSONArray = JSONArray().apply {
            entries.forEach { entry -> put(entry.item.json()
                .put("positionMs", entry.positionMs).put("durationMs", entry.durationMs)
                .put("updatedAt", entry.updatedAt).put("persistedGrant", entry.persistedGrant)) }
    }

    /** The small atomic delta is the commit point; compaction is an optional optimization. */
    private fun commitDelta(context: Context, before: Snapshot, delta: Delta) {
        val next = makeSnapshot(context, before.base, delta)
        try {
            write(deltaStore(context), JSONObject().put("version", 1).put("items", entriesJson(delta.upserts.values))
                .put("removed", JSONArray(delta.removed.toList())), MAX_DELTA_BYTES)
            cached = next.copy(stamp = fingerprint(context))
        } catch (error: Exception) { cached = null; throw error }
        if (delta.upserts.size + delta.removed.size >= COMPACT_AFTER_IDS) {
            // A crash after the base commit can replay the same upserts/tombstones safely.
            // Never clear a delta before the replacement base has committed successfully.
            runCatching {
                write(store(context), JSONObject().put("version", 1).put("items", entriesJson(next.entries.values)), MAX_BYTES)
                deltaStore(context).delete()
                cached = null
            }.onFailure { cached = null }
        }
    }

    private fun write(file: AtomicFile, root: JSONObject, maximum: Int) {
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= maximum) { "HISTORY_TOO_LARGE" }
        val output = file.startWrite()
        try {
            output.write(bytes); file.finishWrite(output)
            // AtomicFile can log a failed final rename without throwing. Never
            // discard the durable delta until the committed bytes are verified.
            check(readBytes(file, maximum)?.contentEquals(bytes) == true) { "HISTORY_WRITE_FAILED" }
        }
        catch (error: Exception) { file.failWrite(output); throw error }
    }
}
