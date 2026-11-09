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
    private const val MAX_ITEMS = 100
    private const val MAX_BYTES = 512 * 1024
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

    fun record(context: Context, item: MediaPlaylistStore.Item, positionMs: Long,
               durationMs: Long, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lastQueued) {
            if (!force && now - (lastQueued[item.id] ?: -6000L) < 5000L) return
            lastQueued[item.id] = now
            while (lastQueued.size > MAX_ITEMS * 2) lastQueued.remove(lastQueued.keys.first())
        }
        val app = context.applicationContext
        io.execute {
            runCatching {
                val persisted = hasPersistedReadGrant(app, item)
                val next = Entry(item, positionMs.coerceAtLeast(0), durationMs, System.currentTimeMillis(), persisted)
                synchronized(this) {
                    write(app, (listOf(next) + recent(app).filter { it.item.id != item.id }).take(MAX_ITEMS))
                }
            }
        }
    }

    /**
     * Worker only. Choosing the same SAF document again refreshes its title and
     * grant, but is not a playback-position update. In particular it must not
     * race the player's history lookup by replacing an existing position with 0.
     */
    @Synchronized
    fun rememberOpenedDocument(context: Context, item: MediaPlaylistStore.Item) {
        require(item.isLocal())
        val app = context.applicationContext
        val entries = recent(app)
        val previous = entries.firstOrNull { it.item.id == item.id }
        val next = Entry(item, previous?.positionMs ?: 0L, previous?.durationMs ?: -1L,
            System.currentTimeMillis(), hasPersistedReadGrant(app, item))
        write(app, (listOf(next) + entries.filter { it.item.id != item.id }).take(MAX_ITEMS))
    }

    /** Worker only; no library scanning and no engine initialization. */
    @Synchronized
    fun recent(context: Context): List<Entry> = runCatching {
        val file = store(context)
        // openRead also recovers AtomicFile's backup. Checking the base file
        // first would discard a valid history after an interrupted write.
        val bytes = file.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                if (output.size() + count > MAX_BYTES) return@runCatching emptyList<Entry>()
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        if (root.optInt("version") != 1) return@runCatching emptyList<Entry>()
        val entries = root.getJSONArray("items")
        if (entries.length() > MAX_ITEMS) return@runCatching emptyList<Entry>()
        (0 until entries.length()).mapNotNull { index ->
            val obj = entries.optJSONObject(index) ?: return@mapNotNull null
            val item = MediaPlaylistStore.item(obj.optString("url"), obj.optString("kind"),
                obj.optString("title"), mapOf("Referer" to obj.optString("referer"),
                    "User-Agent" to obj.optString("userAgent"))) ?: return@mapNotNull null
            if (item.id != obj.optString("id")) return@mapNotNull null
            Entry(item, obj.optLong("positionMs").coerceAtLeast(0), obj.optLong("durationMs", -1),
                obj.optLong("updatedAt"), obj.optBoolean("persistedGrant"))
        }.distinctBy { it.item.id }.sortedByDescending { it.updatedAt }
    }.getOrElse { emptyList() }

    fun position(context: Context, id: String): Long = recent(context).firstOrNull { it.item.id == id }
        ?.let { MediaLocalSourcePolicy.resumePosition(it.positionMs, it.durationMs) } ?: 0L

    fun forget(context: Context, id: String, done: () -> Unit) {
        val app = context.applicationContext
        io.execute {
            runCatching { synchronized(this) { write(app, recent(app).filter { it.item.id != id }) } }
            android.os.Handler(android.os.Looper.getMainLooper()).post(done)
        }
    }

    private fun store(context: Context): AtomicFile =
        AtomicFile(File(context.noBackupFilesDir, "media_playback_history_v1.json"))

    private fun hasPersistedReadGrant(context: Context, item: MediaPlaylistStore.Item): Boolean =
        item.isLocal() && context.contentResolver.persistedUriPermissions.any {
            it.isReadPermission && it.uri == Uri.parse(item.url)
        }

    private fun write(context: Context, entries: List<Entry>) {
        val list = entries.toMutableList()
        fun encode() = JSONObject().put("version", 1).put("items", JSONArray().apply {
            list.forEach { entry -> put(entry.item.json()
                .put("positionMs", entry.positionMs).put("durationMs", entry.durationMs)
                .put("updatedAt", entry.updatedAt).put("persistedGrant", entry.persistedGrant)) }
        }).toString().toByteArray(Charsets.UTF_8)
        var bytes = encode()
        while (bytes.size > MAX_BYTES && list.isNotEmpty()) { list.removeAt(list.lastIndex); bytes = encode() }
        val file = store(context)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
    }
}
