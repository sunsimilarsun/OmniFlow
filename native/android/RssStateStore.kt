package dev.omniflow.omniflow

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Single RSS-domain writer. ZIP uninstall never removes these persistent user files. */
internal class RssStateStore(context: Context) {
    private val directory = File(context.filesDir, "omniflow_rss_v1")
    private val authority = AtomicFile(File(directory, "subscriptions.json"))
    private val cacheFile = AtomicFile(File(directory, "rebuildable_cache.json"))
    private val mutex = mutexes.getOrPut(directory.absolutePath) { Any() }

    data class Config(
        val revision: Long = 0,
        val sources: List<RssSubscription> = emptyList(),
        val read: Set<String> = emptySet(),
        val favorites: Set<String> = emptySet()
    )
    data class Status(
        val fetchedAt: Long = 0, val attemptedAt: Long = 0, val retryAt: Long = 0,
        val error: String = "", val inFlight: Boolean = false,
        val value: String = "", val history: List<String> = emptyList()
    )
    data class Cache(
        val articles: List<RssArticle> = emptyList(),
        val status: Map<String, Status> = emptyMap()
    )

    private fun arrayStrings(json: JSONArray?, limit: Int): Set<String> {
        val out = linkedSetOf<String>()
        if (json == null || json.length() > limit) throw RssDomainFailure("STATE_INVALID")
        for (i in 0 until json.length()) {
            val value = json.optString(i)
            if (!value.matches(Regex("[a-f0-9]{32}"))) throw RssDomainFailure("STATE_INVALID")
            out.add(value)
        }
        return out
    }
    private fun parseConfig(bytes: ByteArray): Config {
        if (bytes.size > 192 * 1024) throw RssDomainFailure("STATE_TOO_LARGE")
        val doc = JSONObject(String(bytes, Charsets.UTF_8))
        if (doc.optInt("schemaVersion") != 1) throw RssDomainFailure("STATE_VERSION")
        val list = doc.getJSONArray("sources")
        if (list.length() > 200) throw RssDomainFailure("STATE_TOO_LARGE")
        val sources = (0 until list.length()).map { i ->
            val value = list.getJSONObject(i)
            RssDomain.source(RssSubscription(
                id = value.getString("id"), title = value.getString("title"),
                endpoint = value.getString("endpoint"),
                folder = value.optString("folder", "未分类"),
                refreshMinutes = value.optInt("refreshMinutes", 30),
                include = value.optString("include"),
                exclude = value.optString("exclude"),
                kind = value.optString("kind", "rss"),
                metricPath = value.optString("metricPath", "data.remaining")))
        }
        if (sources.map { it.id }.toSet().size != sources.size ||
            sources.map { it.endpoint }.toSet().size != sources.size)
            throw RssDomainFailure("STATE_DUPLICATE")
        return Config(doc.getLong("revision"), sources,
            arrayStrings(doc.optJSONArray("read"), 12000),
            arrayStrings(doc.optJSONArray("favorites"), 12000))
    }

    private fun encodeConfig(value: Config): ByteArray =
        JSONObject().put("schemaVersion", 1).put("revision", value.revision)
            .put("sources", JSONArray().also { output ->
                value.sources.forEach { item ->
                    output.put(JSONObject()
                        .put("id", item.id).put("title", item.title)
                        .put("endpoint", item.endpoint).put("folder", item.folder)
                        .put("refreshMinutes", item.refreshMinutes)
                        .put("include", item.include).put("exclude", item.exclude)
                        .put("kind", item.kind).put("metricPath", item.metricPath))
                }
            })
            .put("read", JSONArray(value.read.toList()))
            .put("favorites", JSONArray(value.favorites.toList()))
            .toString().toByteArray(Charsets.UTF_8)

    private fun read(file: AtomicFile, limit: Int): ByteArray? {
        // AtomicFile may need to restore a .bak after a process crash.
        if (file.baseFile.exists() && file.baseFile.length() > limit)
            throw RssDomainFailure("STATE_TOO_LARGE")
        try {
            val bytes = file.openRead().use { input ->
                val buffer = ByteArray(limit + 1)
                var total = 0
                while (total < buffer.size) {
                    val count = input.read(buffer, total, buffer.size - total)
                    if (count < 0) break
                    total += count
                }
                buffer.copyOf(total)
            }
            if (bytes.size > limit) throw RssDomainFailure("STATE_TOO_LARGE")
            return bytes
        } catch (_: java.io.FileNotFoundException) { return null }
        catch (_: java.io.IOException) { throw RssDomainFailure("STATE_READ_FAILED") }
    }

    private fun write(file: AtomicFile, data: ByteArray, limit: Int) {
        if (data.size > limit) throw RssDomainFailure("STATE_TOO_LARGE")
        if (!directory.exists() && !directory.mkdirs()) throw RssDomainFailure("STATE_WRITE_FAILED")
        val output = try { file.startWrite() }
            catch (_: java.io.IOException) { throw RssDomainFailure("STATE_WRITE_FAILED") }
        try {
            output.write(data)
            file.finishWrite(output)
        } catch (_: Exception) {
            file.failWrite(output)
            throw RssDomainFailure("STATE_WRITE_FAILED")
        }
        // AtomicFile.finishWrite logs some sync/rename failures without throwing.
        // Verify the authoritative bytes before acknowledging the mutation.
        if (read(file, limit)?.contentEquals(data) != true)
            throw RssDomainFailure("STATE_WRITE_UNCERTAIN")
    }

    fun config(): Config = synchronized(mutex) {
        val bytes = read(authority, 192 * 1024) ?: return@synchronized Config()
        try { parseConfig(bytes) }
        catch (error: RssDomainFailure) { throw error }
        catch (_: Exception) { throw RssDomainFailure("STATE_INVALID") }
    }

    fun change(mutate: (Config) -> Config): Config = synchronized(mutex) {
        val prior = config()
        val value = mutate(prior).copy(revision = prior.revision + 1)
        if (value.sources.size > 200 ||
            value.sources.map { it.id }.toSet().size != value.sources.size ||
            value.sources.map { it.endpoint }.toSet().size != value.sources.size)
            throw RssDomainFailure("SUBSCRIPTION_DUPLICATE_OR_FULL")
        value.sources.forEach { RssDomain.source(it) }
        write(authority, encodeConfig(value), 192 * 1024)
        value
    }

    fun upsert(item: RssSubscription): Boolean = synchronized(mutex) {
        val checked = RssDomain.source(item)
        var prior: RssSubscription? = null
        var inserted = false
        change { old ->
            val other = old.sources.firstOrNull {
                it.endpoint == checked.endpoint && it.id != checked.id }
            if (other != null) throw RssDomainFailure("SUBSCRIPTION_DUPLICATE")
            prior = old.sources.firstOrNull { it.id == checked.id }
            inserted = prior == null
            old.copy(sources = if (inserted) old.sources + checked
                else old.sources.map { if (it.id == checked.id) checked else it })
        }
        // Source or filtering semantics changed. Never show a previous origin's
        // article text or API metric under the new source after editing.
        val changed = prior?.let {
            it.endpoint != checked.endpoint || it.kind != checked.kind ||
                it.metricPath != checked.metricPath || it.include != checked.include ||
                it.exclude != checked.exclude
        } ?: false
        if (changed) {
            val current = cache()
            saveCache(current.copy(
                articles = current.articles.filterNot { it.sourceId == checked.id },
                status = current.status - checked.id))
        }
        inserted
    }

    fun remove(id: String) {
        change { old -> old.copy(sources = old.sources.filterNot { it.id == id }) }
        synchronized(mutex) {
            val cache = cache()
            saveCache(cache.copy(articles = cache.articles.filterNot { it.sourceId == id },
                status = cache.status - id))
        }
    }

    fun importOpml(xml: String): Pair<Int, Int> {
        val parsed = RssDomain.decodeOpml(xml)
        var added = 0
        var duplicates = 0
        change { old ->
            val endpoints = old.sources.map { it.endpoint }.toMutableSet()
            val additions = ArrayList<RssSubscription>()
            for (item in parsed) {
                if (!endpoints.add(item.endpoint)) duplicates++
                else {
                    val currentIds = (old.sources + additions).map { it.id }.toSet()
                    var candidate = item
                    var suffix = 2
                    while (candidate.id in currentIds) {
                        candidate = item.copy(id = "${item.id}_$suffix")
                        suffix++
                    }
                    additions.add(candidate)
                    added++
                }
            }
            old.copy(sources = old.sources + additions)
        }
        return added to duplicates
    }

    fun markRead(ids: Iterable<String>, favorite: Boolean? = null) {
        val safe = ids.filter { it.matches(Regex("[a-f0-9]{32}")) }.take(200).toSet()
        change { old ->
            if (favorite == null) old.copy(read = (old.read + safe).toList().takeLast(12000).toSet())
            else old.copy(favorites = if (favorite) (old.favorites + safe).toList().takeLast(12000).toSet()
                else old.favorites - safe)
        }
    }

    private fun parseCache(bytes: ByteArray): Cache {
        val doc = JSONObject(String(bytes, Charsets.UTF_8))
        if (doc.optInt("schemaVersion") != 1) throw RssDomainFailure("CACHE_INVALID")
        val items = doc.getJSONArray("articles")
        if (items.length() > 5000) throw RssDomainFailure("CACHE_INVALID")
        val articles = (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            RssArticle(item.getString("id"), item.getString("sourceId"),
                item.getString("title"), item.optString("url"),
                item.optString("body"), item.optString("published"))
        }
        val statuses = linkedMapOf<String, Status>()
        val map = doc.getJSONObject("status")
        for (key in map.keys()) {
            val s = map.getJSONObject(key)
            val history = s.optJSONArray("history") ?: JSONArray()
            statuses[key] = Status(s.optLong("fetchedAt"), s.optLong("attemptedAt"),
                s.optLong("retryAt"), s.optString("error"), s.optBoolean("inFlight"),
                s.optString("value"), (0 until minOf(history.length(), 16)).map {
                    history.optString(it).take(128)
                })
        }
        return Cache(articles, statuses)
    }

    fun cache(): Cache = synchronized(mutex) {
        val bytes = read(cacheFile, 2 * 1024 * 1024) ?: return@synchronized Cache()
        try { parseCache(bytes) }
        catch (_: Exception) { Cache() } // Rebuildable data, not domain authority.
    }

    private fun saveCache(cache: Cache) {
        val doc = JSONObject().put("schemaVersion", 1)
        doc.put("articles", JSONArray().also { list ->
            for (item in cache.articles.take(5000)) list.put(
                JSONObject().put("id", item.id).put("sourceId", item.sourceId)
                    .put("title", item.title).put("url", item.url)
                    .put("body", item.body).put("published", item.published))
        })
        doc.put("status", JSONObject().also { map ->
            cache.status.forEach { (id, s) ->
                map.put(id, JSONObject().put("fetchedAt", s.fetchedAt)
                    .put("attemptedAt", s.attemptedAt).put("retryAt", s.retryAt)
                    .put("error", s.error).put("inFlight", s.inFlight)
                    .put("value", s.value).put("history", JSONArray(s.history)))
            }
        })
        write(cacheFile, doc.toString().toByteArray(Charsets.UTF_8), 2 * 1024 * 1024)
    }

    fun markStart(id: String, now: Long) = synchronized(mutex) {
        val current = cache()
        val prior = current.status[id] ?: Status()
        saveCache(current.copy(status = current.status + (id to prior.copy(
            attemptedAt = now, inFlight = true, error = ""))))
    }

    /**
     * Generation check before publishing. A concurrent source edit/delete cannot
     * reintroduce data from the old URL or overwrite new-generation results.
     */
    fun finish(source: RssSubscription, items: List<RssArticle>?, value: String?,
               error: String, retryAt: Long, now: Long): Boolean = synchronized(mutex) {
        if (config().sources.none { it == source }) return@synchronized false
        val old = cache()
        val previous = old.status[source.id] ?: Status()
        val succeeded = error.isEmpty()
        val entry = if (succeeded) {
            "${now}:ok:${if (source.kind == "api") "metric" else items?.size ?: 0}"
        } else "${now}:error:${error.take(48)}"
        // Historical cards contain counts and error codes, never API values/URLs.
        val history = (listOf(entry) + previous.history).take(16)
        val next = previous.copy(
            fetchedAt = if (succeeded) now else previous.fetchedAt,
            attemptedAt = now, retryAt = retryAt, error = error, inFlight = false,
            value = if (succeeded) value.orEmpty().take(256) else previous.value,
            history = history)
        val updated = if (items != null && succeeded)
            (old.articles.filterNot { it.sourceId == source.id } + items.take(120)).takeLast(5000)
        else old.articles
        saveCache(old.copy(articles = updated, status = old.status + (source.id to next)))
        true
    }

    companion object {
        private val mutexes = ConcurrentHashMap<String, Any>()
    }
}
