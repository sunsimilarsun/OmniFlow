package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** Bounded private snapshots; Intents carry a token, never an entire playlist. */
internal object MediaPlaylistStore {
    const val MAX_ITEMS = 40
    private const val MAX_BYTES = 96 * 1024
    private const val TTL_MS = 60 * 60 * 1000L
    private const val MAX_FILES = 12
    private val tokenPattern = Regex("[a-f0-9]{32}")
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "omniflow-playlist-store").apply { isDaemon = true } }
    private val memory = LinkedHashMap<String, Snapshot>()
    data class Item(val id: String, val url: String, val kind: String, val title: String,
                    val referer: String, val userAgent: String) {
        /** A positive audio hint, not a guess from a temporarily empty video surface. */
        fun isAudio(): Boolean {
            val type = kind.uppercase(java.util.Locale.ROOT)
            if (type == "AUDIO" || type.startsWith("AUDIO/") || type in setOf("MP3", "M4A", "AAC", "OGG", "FLAC", "WAV", "OPUS")) return true
            if (type in setOf("HLS", "DASH", "VIDEO")) return false
            val ext = runCatching { Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT) }.getOrNull()
            return ext in setOf("mp3", "m4a", "aac", "ogg", "oga", "flac", "wav", "opus")
        }
        fun headers(): Map<String, String> = MediaSourcePolicy.safeHeaders(
            url, mapOf("Referer" to referer, "User-Agent" to userAgent))
        fun isLocal(): Boolean = url.startsWith("content://", ignoreCase = true)
        fun originLabel(): String = if (isLocal()) "本地文件" else runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        fun displayTitle(): String {
            val raw = title.trim().take(160)
            val parsed = runCatching { Uri.parse(raw) }.getOrNull()
            val scheme = parsed?.scheme?.lowercase(java.util.Locale.ROOT)
            if (scheme == "http" || scheme == "https") {
                return parsed?.host?.takeIf { it.isNotBlank() }?.take(160)
                    ?: originLabel().takeIf { it.isNotBlank() }?.take(160)
                    ?: "OmniFlow 媒体"
            }
            return raw.ifBlank {
                originLabel().takeIf { it.isNotBlank() }?.take(160) ?: "OmniFlow 媒体"
            }
        }
        fun json() = JSONObject().put("id", id).put("url", url).put("kind", kind)
            .put("title", title).put("referer", referer).put("userAgent", userAgent)
    }
    private data class Snapshot(val createdAt: Long, val items: List<Item>)
    fun item(url: String, kind: String, title: String, headers: Map<String, String>): Item? {
        if (url.length > 8192) return null
        // A content URI remains a capability: the entry Activity verifies and
        // retains the actual grant; the owner checks readability again on I/O.
        val local = MediaLocalSourcePolicy.contentUri(url)
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: local ?: return null
        val clean = if (local != null) emptyMap() else MediaSourcePolicy.safeHeaders(safe, headers)
        val id = MediaOfflineDownloads.stableId(safe, clean)
        return Item(id, safe, kind.take(20), title.take(160), clean["Referer"].orEmpty().take(512), clean["User-Agent"].orEmpty().take(1024))
    }
    /**
     * Compat entry for the old integrated discovery UI. The only supported
     * inputs are trusted in-process candidate objects exposing public getters.
     * There is no class-level dependency on the discovery implementation.
     * Future callers should supply validated Item values through publishItems.
     */
    fun publish(context: Context, selected: Any, candidates: List<*>, title: String): String? {
        val chosen = importCandidate(selected, title) ?: return null
        val others = candidates.take(MAX_ITEMS).mapNotNull { importCandidate(it, title) }
        return publishItems(context, chosen, others)
    }

    /** Independent player queue entry, with only media-owned values. */
    fun publishItems(context: Context, selected: Item, candidates: List<Item>): String? {
        val chosen = item(selected.url, selected.kind, selected.title, selected.headers())
            ?: return null
        val items = arrayListOf(chosen)
        var bytes = chosen.json().toString().toByteArray(Charsets.UTF_8).size + 256
        for (source in candidates.take(MAX_ITEMS)) {
            val next = item(source.url, source.kind, source.title, source.headers()) ?: continue
            if (items.any { it.id == next.id }) continue
            val count = next.json().toString().toByteArray(Charsets.UTF_8).size + 2
            if (items.size >= MAX_ITEMS || bytes + count > MAX_BYTES) break
            items.add(next); bytes += count
        }
        return publishSnapshot(context, items)
    }

    /** User-edited queues preserve order and fail atomically instead of truncating. */
    fun publishOrdered(context: Context, items: List<Item>): String {
        val checked = validateItems(items)
        return publishSnapshot(context, checked)
    }

    fun validateItems(items: List<Item>): List<Item> {
        require(items.isNotEmpty() && items.size <= MAX_ITEMS) { "每个队列或歌单需要 1–$MAX_ITEMS 项" }
        require(items.map { it.id }.toSet().size == items.size) { "队列包含重复媒体" }
        val checked = items.map { source ->
            val validated = item(source.url, source.kind, source.title,
                mapOf("Referer" to source.referer, "User-Agent" to source.userAgent))
            require(validated != null && validated == source) { "媒体地址或请求上下文无效，未保存" }
            validated
        }
        val bytes = JSONArray().apply { checked.forEach { put(it.json()) } }.toString().toByteArray(Charsets.UTF_8).size
        require(bytes + 256 <= MAX_BYTES) { "队列内容过大，未保存" }
        return checked.toList()
    }

    private fun publishSnapshot(context: Context, items: List<Item>): String {
        val token = UUID.randomUUID().toString().replace("-", "")
        val snapshot = Snapshot(System.currentTimeMillis(), items.toList())
        synchronized(memory) {
            memory[token] = snapshot
            while (memory.size > MAX_FILES) memory.remove(memory.keys.first())
        }
        val app = context.applicationContext
        io.execute { runCatching { persist(app, token, snapshot) } }
        return token
    }

    private fun importCandidate(value: Any?, title: String): Item? {
        if (value == null) return null
        if (value is Item) return item(value.url, value.kind, value.title, value.headers())
        // Transitional adapter: no Browser class is loaded or referenced here.
        // Fail closed if a differently shaped object is passed to the old UI.
        if (!value.javaClass.name.startsWith("dev.omniflow.omniflow.") ||
            value.javaClass.simpleName != "Candidate") return null
        return runCatching {
            val type = value.javaClass
            val url = type.getMethod("getUrl").invoke(value) as? String ?: return null
            val kind = type.getMethod("getKind").invoke(value) as? String ?: return null
            val offered = type.getMethod("getSafeHeaders").invoke(value) as? Map<*, *>
                ?: emptyMap<Any, Any>()
            val headers = mapOf(
                "Referer" to (offered["Referer"] as? String).orEmpty(),
                "User-Agent" to (offered["User-Agent"] as? String).orEmpty(),
            )
            item(url, kind, title, headers)
        }.getOrNull()
    }
    /** Worker call only. Missing/expired/corrupt tokens never rewrite other state. */
    fun load(context: Context, token: String?): List<Item>? {
        if (token == null || !tokenPattern.matches(token)) return null
        synchronized(memory) { memory[token] }?.let { if (validTime(it.createdAt)) return it.items }
        return runCatching {
            val file = File(directory(context), "$token.json")
            if (!file.isFile || file.length() !in 1L..MAX_BYTES.toLong()) return null
            val raw = AtomicFile(file).openRead().use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (true) {
                    val n = stream.read(chunk); if (n < 0) break
                    if (buffer.size() + n > MAX_BYTES) return null
                    buffer.write(chunk, 0, n)
                }
                buffer.toString("UTF-8")
            }
            val obj = JSONObject(raw)
            if (obj.optInt("version") != 1 || !validTime(obj.getLong("createdAt"))) return null
            val records = obj.getJSONArray("items")
            if (records.length() !in 1..MAX_ITEMS) return null
            val list = ArrayList<Item>()
            for (i in 0 until records.length()) {
                val j = records.getJSONObject(i)
                val next = item(j.getString("url"), j.getString("kind"), j.getString("title"),
                    mapOf("Referer" to j.optString("referer"), "User-Agent" to j.optString("userAgent"))) ?: return null
                if (next.id != j.getString("id") || list.any { it.id == next.id }) return null
                list.add(next)
            }
            list.toList()
        }.getOrNull()
    }
    private fun validTime(time: Long): Boolean {
        val now = System.currentTimeMillis()
        return time >= 0 && time <= now && now - time <= TTL_MS
    }
    private fun directory(context: Context) = File(context.cacheDir, "omniflow_player_lists_v1")
    private fun persist(context: Context, token: String, snapshot: Snapshot) {
        val dir = directory(context)
        check(dir.isDirectory || dir.mkdirs())
        val value = JSONObject().put("version", 1).put("createdAt", snapshot.createdAt)
            .put("items", JSONArray().apply { snapshot.items.forEach { put(it.json()) } })
            .toString().toByteArray(Charsets.UTF_8)
        require(value.size <= MAX_BYTES)
        val file = AtomicFile(File(dir, "$token.json"))
        val output = file.startWrite()
        try { output.write(value); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
        val files = dir.listFiles()?.filter { it.isFile && tokenPattern.matches(it.name.removeSuffix(".json")) && it.extension == "json" }.orEmpty()
        files.sortedByDescending { it.lastModified() }.forEachIndexed { i, f ->
            if (f.name != "$token.json" && (i >= MAX_FILES || !validTime(f.lastModified()))) f.delete()
        }
    }
}

/** Durable named playlists, separate from expiring launch snapshots and downloads. Worker calls only. */
internal object MediaSavedPlaylistStore {
    const val MAX_PLAYLISTS = 32
    private const val MAX_BYTES = 2 * 1024 * 1024
    private val idPattern = Regex("[a-f0-9]{32}")
    data class Playlist(val id: String, val name: String, val items: List<MediaPlaylistStore.Item>)

    @Synchronized fun list(context: Context): List<Playlist> {
        val file = file(context)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
        return try {
            val raw = file.openRead().use { stream ->
                val bytes = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (true) {
                    val n = stream.read(chunk); if (n < 0) break
                    require(bytes.size() + n <= MAX_BYTES)
                    bytes.write(chunk, 0, n)
                }
                bytes.toString("UTF-8")
            }
            MediaPortableJsonGuard.rejectDuplicateKeys(raw)
            val root = JSONObject(raw)
            require(root.getInt("version") == 1)
            val rows = root.getJSONArray("playlists")
            require(rows.length() <= MAX_PLAYLISTS)
            val result = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val id = row.getString("id"); require(idPattern.matches(id))
                val records = row.getJSONArray("items")
                val items = (0 until records.length()).map { n ->
                    val item = records.getJSONObject(n)
                    MediaPlaylistStore.Item(item.getString("id"), item.getString("url"), item.getString("kind"),
                        item.getString("title"), item.getString("referer"), item.getString("userAgent"))
                }
                Playlist(id, validName(row.getString("name")), MediaPlaylistStore.validateItems(items))
            }
            require(result.map { it.id }.toSet().size == result.size)
            result
        } catch (error: Exception) { throw IllegalStateException("歌单文件暂不可读，原记录已保留", error) }
    }

    @Synchronized fun save(context: Context, name: String, items: List<MediaPlaylistStore.Item>, id: String? = null): Playlist {
        val rows = list(context).toMutableList()
        val target = id?.let { requested -> rows.indexOfFirst { it.id == requested }.also { require(it >= 0) { "歌单已不存在" } } }
        if (target == null) require(rows.size < MAX_PLAYLISTS) { "最多保存 $MAX_PLAYLISTS 个歌单" }
        val saved = Playlist(id ?: UUID.randomUUID().toString().replace("-", ""), validName(name), MediaPlaylistStore.validateItems(items))
        if (target == null) rows.add(saved) else rows[target] = saved
        persist(context, rows)
        return saved
    }

    @Synchronized fun append(context: Context, id: String, items: List<MediaPlaylistStore.Item>): Playlist {
        val original = list(context).firstOrNull { it.id == id } ?: error("歌单已不存在")
        MediaPlaylistStore.validateItems(items)
        return save(context, original.name, (original.items + items).distinctBy { it.id }, id)
    }

    @Synchronized fun rename(context: Context, id: String, name: String): Playlist {
        val latest = list(context).firstOrNull { it.id == id } ?: error("歌单已不存在")
        return save(context, name, latest.items, id)
    }

    @Synchronized fun edit(context: Context, expected: Playlist, items: List<MediaPlaylistStore.Item>): Playlist {
        val latest = list(context).firstOrNull { it.id == expected.id } ?: error("歌单已不存在")
        check(latest == expected) { "歌单已在其他页面改变，请重新打开编辑" }
        return save(context, latest.name, items, latest.id)
    }

    @Synchronized fun remove(context: Context, id: String) {
        val rows = list(context)
        require(rows.any { it.id == id }) { "歌单已不存在" }
        persist(context, rows.filterNot { it.id == id })
    }

    private fun validName(name: String): String {
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= 80 && clean.none { it.code < 32 || it.code == 127 }) { "歌单名称需要 1–80 个可显示字符" }
        return clean
    }
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "media_saved_playlists_v1.json"))
    private fun persist(context: Context, playlists: List<Playlist>) {
        val raw = JSONObject().put("version", 1).put("playlists", JSONArray().apply {
            playlists.forEach { playlist -> put(JSONObject().put("id", playlist.id).put("name", playlist.name)
                .put("items", JSONArray().apply { playlist.items.forEach { put(it.json()) } })) }
        }).toString()
        val bytes = raw.toByteArray(Charsets.UTF_8); require(bytes.size <= MAX_BYTES) { "歌单存储已满" }
        val target = file(context)
        val output = target.startWrite()
        try {
            output.write(bytes); output.fd.sync(); target.finishWrite(output)
            check(target.openRead().use { it.readBytes().toString(Charsets.UTF_8) } == raw) { "歌单保存结果未确认，请重新打开核对" }
        } catch (error: Exception) { target.failWrite(output); throw error }
    }
}
