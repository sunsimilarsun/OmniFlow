package dev.omniflow.omniflow

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
internal class MediaAutoSaveAndroidBackend(private val app: Context) : MediaAutoSaveQueue.Backend {
    private val resolver get() = app.contentResolver
    private val directory get() = File(app.cacheDir, "media_auto_exports").apply {
        if (!isDirectory && !mkdirs()) throw MediaTransferException("STORAGE_ERROR")
    }

    override fun ready(record: MediaAutoSaveStore.Record): Boolean =
        MediaAutoSave.hasDestination(app) &&
            MediaOfflineDownloads.getManager(app).downloadIndex.getDownload(record.id)?.state == Download.STATE_COMPLETED

    override fun failure(record: MediaAutoSaveStore.Record): String? {
        val task = MediaOfflineDownloads.getManager(app).downloadIndex.getDownload(record.id)
        if (task?.state == Download.STATE_COMPLETED || MediaAutoCache.retrying(app, record.id)) return null
        MediaAutoCache.failureReason(app, record.id)?.let { return it }
        if (task?.state == Download.STATE_FAILED)
            return MediaOfflineDownloads.lastFailure(app, record.id) ?: "CACHE_FAILED"
        return null
    }

    override fun directory(record: MediaAutoSaveStore.Record): String? = record.directory ?:
        if (Build.VERSION.SDK_INT < 29) MediaAutoSave.destinationTree(app)?.toString() else null

    private fun tree(record: MediaAutoSaveStore.Record): Uri =
        (record.directory?.toUri() ?: MediaAutoSave.destinationTree(app))
            ?.takeIf { MediaAutoSave.hasTreePermission(app, it) } ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")

    override fun prepare(record: MediaAutoSaveStore.Record, cancelled: AtomicBoolean,
                         progress: (String, Int?) -> Unit): MediaAutoSaveQueue.Prepared {
        val source = MediaOfflineDownloads.completeExportSource(app, record.id)
        val output = File(directory, "${record.token}.part")
        try {
            val needed = source.download.bytesDownloaded.coerceAtLeast(1L)
            val available = StatFs(directory.absolutePath).availableBytes
            // Private staging and public publication can temporarily coexist on the same volume.
            if (needed > (available - 32L * 1024 * 1024).coerceAtLeast(0L) / 2)
                throw MediaTransferException("LOW_SPACE")
            val adaptive = MediaAdaptiveExport.isAdaptive(source.download)
            if (adaptive) {
                MediaAdaptiveExport.transmux(app, source.download.request.toMediaItem(), source.dataSourceFactory,
                    output, cancelled) { stage, percent, _ -> progress(stage, percent) }
            } else {
                val data = source.dataSourceFactory.createDataSource()
                try {
                    data.open(DataSpec.Builder().setUri(source.download.request.uri).build())
                    output.outputStream().use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            if (cancelled.get()) throw MediaTransferException("EXPORT_CANCELLED")
                            val count = data.read(buffer, 0, buffer.size)
                            if (count == C.RESULT_END_OF_INPUT) break
                            sink.write(buffer, 0, count)
                            copied += count
                            progress("正在生成媒体文件", if (source.download.contentLength > 0)
                                ((copied.toDouble() * 100 / source.download.contentLength).toInt()).coerceIn(0, 100) else null)
                        }
                        sink.flush()
                        sink.fd.sync()
                        if (copied <= 0 || (source.download.contentLength > 0 && copied != source.download.contentLength))
                            throw MediaTransferException("EXPORT_INCOMPLETE")
                    }
                } finally { data.close() }
            }
            val format = if (adaptive) "video/mp4" to "mp4" else progressiveFormat(source.download, output)
            return MediaAutoSaveQueue.Prepared(output, format.first, format.second) { source.reference.close() }
        } catch (error: Exception) {
            output.delete()
            source.reference.close()
            throw error
        }
    }

    internal fun progressiveFormat(download: Download, file: File): Pair<String, String> {
        sniffFormat(file)?.let { return it }
        val mime = download.request.mimeType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (mime in setOf("audio/flac", "audio/x-flac")) return "audio/flac" to "flac"
        if (mime == "audio/opus") return "audio/ogg" to "opus"
        val byMime = when (mime) {
            "video/mp4" -> "mp4"
            "audio/mp4" -> "m4a"
            "video/webm" -> "webm"
            "audio/mpeg" -> "mp3"
            "audio/aac" -> "aac"
            "audio/ogg" -> "ogg"
            "audio/wav", "audio/x-wav" -> "wav"
            else -> null
        }
        if (byMime != null) return mime to byMime
        return when (download.request.uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4" to "mp4"
            "m4a" -> "audio/mp4" to "m4a"
            "webm" -> "video/webm" to "webm"
            "mp3" -> "audio/mpeg" to "mp3"
            "aac" -> "audio/aac" to "aac"
            "ogg", "oga" -> "audio/ogg" to "ogg"
            "wav" -> "audio/wav" to "wav"
            "flac" -> "audio/flac" to "flac"
            "opus" -> "audio/ogg" to "opus"
            else -> "application/octet-stream" to "bin"
        }
    }

    override fun find(record: MediaAutoSaveStore.Record): MediaAutoSaveQueue.Target? {
        if (record.filename.isBlank()) return null
        return if (Build.VERSION.SDK_INT >= 29) findMediaStore(record) else findDocument(record)
    }

    override fun readable(target: MediaAutoSaveQueue.Target): Boolean = try {
        resolver.openFileDescriptor(target.uri.toUri(), "r")?.use { descriptor ->
            descriptor.statSize < 0 || descriptor.statSize == target.bytes
        } ?: false
    } catch (_: java.io.FileNotFoundException) { false }

    @androidx.annotation.RequiresApi(29)
    private fun findMediaStore(record: MediaAutoSaveStore.Record): MediaAutoSaveQueue.Target? {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
        val result = resolver.query(collection, projection,
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(record.filename, RELATIVE_DIRECTORY), null) ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        result.use { cursor ->
            if (!cursor.moveToFirst()) return null
            val id = cursor.getLong(0)
            val target = MediaAutoSaveQueue.Target(android.content.ContentUris.withAppendedId(collection, id).toString(),
                cursor.getInt(2) == 0, cursor.getLong(1))
            val owner = cursor.getString(3)
            if ((owner != null && owner != app.packageName) ||
                (owner == null && target.uri != record.destination) ||
                (record.destination != null && target.uri != record.destination))
                throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
            // A collision is never an instruction to overwrite arbitrary user files.
            if (cursor.moveToNext()) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
            return target
        }
        return null
    }

    private fun pendingName(record: MediaAutoSaveStore.Record) = ".omniflow-${record.token}.part"

    private fun findDocument(record: MediaAutoSaveStore.Record): MediaAutoSaveQueue.Target? {
        val tree = tree(record)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val names = setOf(record.filename, pendingName(record))
        val found = mutableListOf<MediaAutoSaveQueue.Target>()
        val result = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        result.use { cursor ->
            var scanned = 0
            while (cursor.moveToNext()) {
                if (++scanned > 20_000) throw MediaTransferException("SAVE_DIRECTORY_TOO_LARGE")
                val name = cursor.getString(1)
                if (name in names) found += MediaAutoSaveQueue.Target(
                    DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)).toString(),
                    name == record.filename, cursor.getLong(2))
            }
        }
        if (found.size > 1) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
        return found.singleOrNull()
    }

    override fun create(record: MediaAutoSaveStore.Record): MediaAutoSaveQueue.Target {
        find(record)?.let { return it }
        val uri = if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, record.filename)
                put(MediaStore.MediaColumns.MIME_TYPE, record.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_DIRECTORY)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } else {
            val tree = tree(record)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            DocumentsContract.createDocument(resolver, parent, record.mime, pendingName(record))
        } ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        return MediaAutoSaveQueue.Target(uri.toString(), false, 0)
    }

    override fun copy(prepared: MediaAutoSaveQueue.Prepared, target: MediaAutoSaveQueue.Target,
                      cancelled: AtomicBoolean, progress: (Int) -> Unit): Long {
        if (target.published) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
        var written = 0L
        val expected = prepared.file.length()
        val descriptor = resolver.openFileDescriptor(target.uri.toUri(), "rwt")
            ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            prepared.file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled.get()) throw MediaTransferException("EXPORT_CANCELLED")
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    written += count
                    progress((written.toDouble() * 100 / expected.coerceAtLeast(1)).toInt().coerceIn(0, 100))
                }
                output.flush()
                // Local MediaStore files must be durable before publication. SAF providers own their flush protocol.
                if (Build.VERSION.SDK_INT >= 29) output.fd.sync()
            }
        }
        if (written != expected) throw MediaTransferException("EXPORT_INCOMPLETE")
        return written
    }

    override fun publish(record: MediaAutoSaveStore.Record, target: MediaAutoSaveQueue.Target): MediaAutoSaveQueue.Target {
        val before = find(record) ?: throw MediaTransferException("EXPORT_INCOMPLETE")
        if (before.bytes != record.bytes || record.bytes <= 0) throw MediaTransferException("EXPORT_INCOMPLETE")
        if (before.published) return before
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(before.uri.toUri(), values, null, null) != 1)
                throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        } else {
            DocumentsContract.renameDocument(resolver, before.uri.toUri(), record.filename)
                ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
        }
        return find(record) ?: throw MediaTransferException("EXPORT_INCOMPLETE")
    }

    override fun discard(record: MediaAutoSaveStore.Record, target: MediaAutoSaveQueue.Target) {
        val actual = find(record) ?: return
        if (actual.published || actual.uri != target.uri) throw MediaTransferException("SAVE_PUBLICATION_UNCERTAIN")
        val removed = if (Build.VERSION.SDK_INT >= 29) resolver.delete(actual.uri.toUri(), null, null) > 0
            else DocumentsContract.deleteDocument(resolver, actual.uri.toUri())
        if (!removed) throw MediaTransferException("EXPORT_PERMISSION_DENIED")
    }

    override fun clearScratch(record: MediaAutoSaveStore.Record) {
        val file = File(directory, "${record.token}.part")
        if (file.isFile && !file.delete()) throw MediaTransferException("STORAGE_ERROR")
    }

    companion object {
        internal val RELATIVE_DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/OmniFlow/"

        /** A bounded local header read makes extensionless ordinary media export with its actual container. */
        internal fun sniffFormat(file: File): Pair<String, String>? {
            val header = ByteArray(4096)
            val length = file.inputStream().use { it.read(header) }
            if (length < 4) return null
            fun text(start: Int, size: Int) = if (start + size <= length)
                String(header, start, size, Charsets.ISO_8859_1) else ""
            if (length >= 12 && text(4, 4) == "ftyp") {
                return if (text(8, 4).trim() in setOf("M4A", "M4B", "M4P")) "audio/mp4" to "m4a"
                    else if (text(8, 4).trim() !in setOf("heic", "heix", "hevc", "hevx", "mif1", "avif", "avis"))
                        "video/mp4" to "mp4" else null
            }
            if (header.take(4) == listOf(0x1a.toByte(), 0x45.toByte(), 0xdf.toByte(), 0xa3.toByte())) {
                return if (text(0, length).contains("webm")) "video/webm" to "webm" else "video/x-matroska" to "mkv"
            }
            if (text(0, 4) == "fLaC") return "audio/flac" to "flac"
            if (text(0, 3) == "ID3") return "audio/mpeg" to "mp3"
            val first = header[0].toInt() and 0xff
            val second = header[1].toInt() and 0xff
            if (first == 0xff && (second and 0xf6) == 0xf0) return "audio/aac" to "aac"
            if (first == 0xff && (second and 0xe0) == 0xe0 && (second and 0x18) != 0x08 && (second and 0x06) != 0)
                return "audio/mpeg" to "mp3"
            if (text(0, 4) == "RIFF" && text(8, 4) == "WAVE") return "audio/wav" to "wav"
            if (text(0, 4) == "OggS") {
                // Identify only a complete first packet in this bounded beginning-of-stream page.
                // A codec name elsewhere in payload or a continued packet is not format evidence.
                if (length >= 27 && header[4] == 0.toByte() && (header[5].toInt() and 3) == 2) {
                    val segments = header[26].toInt() and 0xff
                    val packetStart = 27 + segments
                    if (segments > 0 && packetStart <= length) {
                        var packetLength = 0
                        var complete = false
                        for (index in 27 until packetStart) {
                            val part = header[index].toInt() and 0xff
                            packetLength += part
                            if (part < 255) { complete = true; break }
                        }
                        if (complete && packetStart + packetLength <= length) {
                            if (packetLength >= 19 && text(packetStart, 8) == "OpusHead")
                                return "audio/ogg" to "opus"
                            if (packetLength >= 30 && header[packetStart] == 1.toByte() &&
                                text(packetStart + 1, 6) == "vorbis") return "audio/ogg" to "ogg"
                        }
                    }
                }
                return "application/ogg" to "ogg"
            }
            return null
        }
    }
}
