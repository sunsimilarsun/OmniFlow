package dev.omniflow.omniflow

import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Serial, recoverable publication protocol. An output is visible only after all bytes are durable. */
internal class MediaAutoSaveQueue(
    private val store: MediaAutoSaveStore,
    private val backend: Backend,
    private val progress: (String, String, Int?) -> Unit = { _, _, _ -> }
) {
    data class Target(val uri: String, val published: Boolean, val bytes: Long)
    data class Prepared(val file: File, val mime: String, val extension: String,
                        private val release: () -> Unit = {}) : Closeable {
        override fun close() { try { file.delete() } finally { release() } }
    }
    interface Backend {
        fun directory(record: MediaAutoSaveStore.Record): String? = record.directory
        fun failure(record: MediaAutoSaveStore.Record): String? = null
        fun ready(record: MediaAutoSaveStore.Record): Boolean
        fun prepare(record: MediaAutoSaveStore.Record, cancelled: AtomicBoolean,
                    progress: (String, Int?) -> Unit): Prepared
        fun find(record: MediaAutoSaveStore.Record): Target?
        fun readable(target: Target): Boolean = true
        fun create(record: MediaAutoSaveStore.Record): Target
        fun copy(prepared: Prepared, target: Target, cancelled: AtomicBoolean, progress: (Int) -> Unit): Long
        fun publish(record: MediaAutoSaveStore.Record, target: Target): Target
        fun discard(record: MediaAutoSaveStore.Record, target: Target)
        fun clearScratch(record: MediaAutoSaveStore.Record)
    }

    fun hasRunnableWork(): Boolean = store.all().any {
        it.state in setOf(MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING) ||
            (it.state == MediaAutoSaveStore.State.WAITING && (backend.failure(it) != null || backend.ready(it)))
    }

    /** Foreground recovery checks saved outputs off-main. Missing/modified user files are never deleted. */
    fun reconcileSaved(limit: Int = 32) {
        store.all().filter { it.state == MediaAutoSaveStore.State.SAVED }.take(limit).forEach { record ->
            val issue = try {
                val target = backend.find(record)
                when {
                    target == null -> "SAVED_FILE_MISSING"
                    !target.published || target.bytes != record.bytes -> "SAVED_FILE_CHANGED"
                    !backend.readable(target) -> "SAVED_FILE_MISSING"
                    else -> null
                }
            } catch (_: Exception) { null } // Unavailable storage is not evidence that a file was deleted.
            if (issue != null) store.update(record.id) {
                if (it.state == MediaAutoSaveStore.State.SAVED && it.token == record.token)
                    it.copy(state = MediaAutoSaveStore.State.FAILED, error = issue, bytes = 0) else it
            }
        }
    }

    /** Each journal row is handled at most once per wakeup, so failed storage cannot create a retry loop. */
    fun drain(cancelled: AtomicBoolean) {
        store.all().forEach { original ->
            if (cancelled.get()) return
            var record = store.get(original.id) ?: return@forEach
            if (record.state !in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING,
                    MediaAutoSaveStore.State.PUBLISHING)) return@forEach
            var prepared: Prepared? = null
            try {
                val old = backend.find(record)
                if (record.state == MediaAutoSaveStore.State.CHECKING && old != null) {
                    if (!old.published || old.bytes != record.bytes) throw MediaTransferException("SAVED_FILE_CHANGED")
                    if (!backend.readable(old)) throw MediaTransferException("SAVED_FILE_MISSING")
                    updateActive(record.id) { it.copy(state = MediaAutoSaveStore.State.SAVED, error = null) }
                    return@forEach
                }
                if (record.state == MediaAutoSaveStore.State.PUBLISHING && old != null &&
                    record.bytes > 0 && old.bytes == record.bytes) {
                    val published = if (old.published) old else backend.publish(record, old)
                    if (!published.published || published.bytes != record.bytes)
                        throw MediaTransferException("EXPORT_INCOMPLETE")
                    store.update(record.id) { it.copy(state = MediaAutoSaveStore.State.SAVED,
                        destination = published.uri, error = null) }
                    runCatching { backend.clearScratch(record) }
                    return@forEach
                }
                if (old != null) {
                    // Never overwrite or delete a visible file whose publication was not journaled.
                    if (old.published) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
                    backend.discard(record, old)
                }
                backend.clearScratch(record)
                if (record.state != MediaAutoSaveStore.State.WAITING || record.destination != null) {
                    record = updateActive(record.id) { it.copy(state = MediaAutoSaveStore.State.WAITING,
                        destination = null, bytes = 0, error = null) } ?: return@forEach
                }
                backend.failure(record)?.let { throw MediaTransferException(it) }
                if (!backend.ready(record)) return@forEach
                checkCancelled(cancelled, record.id)
                record = updateActive(record.id) { it.copy(state = MediaAutoSaveStore.State.EXPORTING, error = null,
                    directory = it.directory ?: backend.directory(it)) }
                    ?: return@forEach
                progress(record.id, "正在生成媒体文件", null)
                val output = backend.prepare(record, cancelled) { stage, percent -> progress(record.id, stage, percent) }
                prepared = output
                checkCancelled(cancelled, record.id)
                if (output.file.length() <= 0) throw MediaTransferException("EXPORT_EMPTY")
                record = updateActive(record.id) { it.copy(
                    filename = MediaAutoSaveStore.filename(it, output.extension), mime = output.mime) } ?: return@forEach
                val target = backend.create(record)
                if (target.published) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
                record = updateActive(record.id) { it.copy(destination = target.uri) } ?: return@forEach
                val written = backend.copy(output, target, cancelled) { progress(record.id, "正在保存媒体文件", it) }
                checkCancelled(cancelled, record.id)
                if (written <= 0 || written != output.file.length()) throw MediaTransferException("EXPORT_INCOMPLETE")
                // Commit the completion proof BEFORE making the file visible.
                record = updateActive(record.id) { it.copy(state = MediaAutoSaveStore.State.PUBLISHING, bytes = written) }
                    ?: return@forEach
                val published = backend.publish(record, target)
                if (!published.published || published.bytes != written) throw MediaTransferException("EXPORT_INCOMPLETE")
                store.update(record.id) { it.copy(state = MediaAutoSaveStore.State.SAVED,
                    destination = published.uri, error = null) }
                progress(record.id, if (record.mime == "application/octet-stream") "已保存原始文件" else "已保存媒体文件", 100)
            } catch (error: Exception) {
                val latest = store.get(record.id) ?: return@forEach
                val found = runCatching { backend.find(latest) }
                val target = found.getOrNull()
                // Publication may have succeeded just before process/storage failure. Keep its proof for recovery.
                if (latest.state == MediaAutoSaveStore.State.PUBLISHING) {
                    store.update(latest.id) { it.copy(state = MediaAutoSaveStore.State.FAILED,
                        error = "SAVE_PUBLICATION_PENDING") }
                    return@forEach
                }
                val discarded = if (target != null && !target.published)
                    runCatching { backend.discard(latest, target) }.isSuccess else found.isSuccess && target == null
                val interrupted = cancelled.get() || latest.state == MediaAutoSaveStore.State.CANCELLED
                val code = if (interrupted) "EXPORT_INTERRUPTED" else
                    (error as? MediaTransferException)?.detail ?: "EXPORT_FAILED"
                store.update(latest.id) { it.copy(
                    state = if (it.state == MediaAutoSaveStore.State.CANCELLED) it.state else
                        if (interrupted) MediaAutoSaveStore.State.WAITING else MediaAutoSaveStore.State.FAILED,
                    destination = if (discarded) null else it.destination, bytes = 0, error = code) }
                progress(record.id, if (interrupted) "保存已暂停，稍后继续" else "保存未完成", null)
            } finally {
                runCatching { prepared?.close() }
            }
        }
    }

    private fun checkCancelled(cancelled: AtomicBoolean, id: String) {
        if (cancelled.get() || store.get(id)?.state == MediaAutoSaveStore.State.CANCELLED)
            throw MediaTransferException("EXPORT_CANCELLED")
    }

    private fun updateActive(id: String, change: (MediaAutoSaveStore.Record) -> MediaAutoSaveStore.Record) =
        store.update(id) {
            if (it.state == MediaAutoSaveStore.State.CANCELLED) throw MediaTransferException("EXPORT_CANCELLED")
            change(it)
        }
}
