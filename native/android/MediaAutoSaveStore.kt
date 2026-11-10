package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Durable user intent only. No source URL, request header or media bytes enter this journal. */
internal class MediaAutoSaveStore(context: Context) {
    enum class State { WAITING, CHECKING, EXPORTING, PUBLISHING, SAVED, FAILED, CANCELLED }
    data class Record(
        val id: String,
        val title: String,
        val token: String = UUID.randomUUID().toString(),
        val state: State = State.WAITING,
        val destination: String? = null,
        val filename: String = "",
        val mime: String = "",
        val bytes: Long = 0,
        val error: String? = null,
        val created: Long = System.currentTimeMillis(),
        val directory: String? = null
    )

    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun all(): List<Record> = synchronized(lock) { read() }
    fun get(id: String): Record? = all().firstOrNull { it.id == id }

    fun request(id: String, title: String, directory: String? = null): Record = synchronized(lock) {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,160}")))
        val records = read().toMutableList()
        val existing = records.indexOfFirst { it.id == id }
        if (existing >= 0) {
            val record = records[existing]
            if (record.state == State.SAVED) {
                val checking = record.copy(state = State.CHECKING, error = null)
                records[existing] = checking
                write(records)
                return@synchronized checking
            }
            if (record.state !in setOf(State.FAILED, State.CANCELLED)) {
                if (record.state != State.SAVED && record.error in setOf("EXPORT_INTERRUPTED", "BACKGROUND_START_RESTRICTED")) {
                    val resumed = record.copy(error = null)
                    records[existing] = resumed
                    write(records)
                    return@synchronized resumed
                }
                return@synchronized record
            }
            // Reuse the same publication identity on retry: a crash must not create duplicate files.
            val replacement = if (record.error in setOf("SAVED_FILE_MISSING", "SAVED_FILE_CHANGED"))
                Record(id, record.title, directory = record.directory) else record.copy(
                    state = if (record.bytes > 0 && record.destination != null) State.PUBLISHING else State.WAITING, error = null)
            records[existing] = replacement
            write(records)
            return@synchronized replacement
        }
        if (records.size >= MAX_RECORDS) throw MediaTransferException("SAVE_QUEUE_FULL")
        val record = Record(id, cleanTitle(title), directory = directory)
        records += record
        write(records)
        record
    }

    fun update(id: String, change: (Record) -> Record): Record? = synchronized(lock) {
        val records = read().toMutableList()
        val index = records.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null
        val old = records[index]
        val replacement = change(old)
        check(replacement.id == old.id && replacement.token == old.token)
        records[index] = replacement
        write(records)
        replacement
    }

    private fun read(): List<Record> {
        val text = preferences.getString(KEY, "[]") ?: "[]"
        try {
            if (text.length > 1024 * 1024) throw IllegalArgumentException()
            val rows = JSONArray(text)
            if (rows.length() > MAX_RECORDS) throw IllegalArgumentException()
            return (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                Record(row.getString("id"), row.getString("title"), row.getString("token"),
                    State.valueOf(row.getString("state")), row.optString("destination").ifBlank { null },
                    row.optString("filename"), row.optString("mime"), row.optLong("bytes"),
                    row.optString("error").ifBlank { null }, row.getLong("created"), row.optString("directory").ifBlank { null })
                    .also {
                        require(it.id.matches(Regex("[A-Za-z0-9_-]{1,160}")))
                        require(UUID.fromString(it.token).toString() == it.token)
                        require(it.bytes >= 0)
                    }
            }.also { require(it.map(Record::id).distinct().size == it.size) }
        } catch (_: Exception) {
            // A damaged journal must not silently reset and republish already saved media.
            throw MediaTransferException("SAVE_JOURNAL_INVALID")
        }
    }

    private fun write(records: List<Record>) {
        val array = JSONArray()
        records.forEach { r -> array.put(JSONObject().put("id", r.id).put("title", r.title)
            .put("token", r.token).put("state", r.state.name).put("destination", r.destination.orEmpty())
            .put("filename", r.filename).put("mime", r.mime).put("bytes", r.bytes)
            .put("error", r.error.orEmpty()).put("created", r.created).put("directory", r.directory.orEmpty())) }
        val editor = preferences.edit()
        editor.putString(KEY, array.toString())
        if (!editor.commit()) // KTX edit(commit=true) cannot report a failed journal commit.
            throw MediaTransferException("PERSISTENCE_FAILED")
    }

    companion object {
        private val lock = Any()
        internal const val PREFERENCES = "omniflow_media_auto_save_v1"
        private const val KEY = "requests"
        private const val MAX_RECORDS = 512
        internal fun cleanTitle(title: String): String = title
            .replace(Regex("[\\p{Cc}\\p{Cf}/\\\\:*?\"<>|]"), " ").trim().take(100).ifBlank { "视频" }
        internal fun filename(record: Record, extension: String): String =
            "${cleanTitle(record.title)}-${record.token.take(8)}.${extension.filter(Char::isLetterOrDigit).take(8).ifBlank { "mp4" }}"
    }
}
