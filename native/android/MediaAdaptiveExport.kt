package dev.omniflow.omniflow

import android.content.Context
import android.media.metrics.LogSessionId
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.StatFs
import android.provider.DocumentsContract
import android.view.Surface
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Cache-only, sample-preserving adaptive export. Never invokes an encoder or decoder. */
@OptIn(UnstableApi::class)
internal object MediaAdaptiveExport {
    data class Snapshot(val id: String, val stage: String, val percent: Int? = null,
                        val details: String = "", val bytes: Long = 0, val error: String? = null,
                        val finished: Boolean = false, val cancelling: Boolean = false)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaMergeExport").apply { isDaemon = true } }
    private val cancellationIo = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaExportCancel").apply { isDaemon = true } }
    @Volatile private var current: Job? = null

    fun isAdaptive(download: Download): Boolean = download.request.mimeType in setOf(
        MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD, "application/vnd.apple.mpegurl") ||
        download.request.data.toString(Charsets.UTF_8).uppercase(java.util.Locale.ROOT) in setOf("HLS", "DASH")

    fun snapshot(): Snapshot? = current?.snapshot
    @Synchronized fun dismiss() { if (current?.snapshot?.finished == true) current = null }
    fun cancel() { current?.cancel() }

    internal enum class Cleanup { DELETED, EMPTY, FAILED }
    internal fun discardDestination(context: Context, destination: Uri): Cleanup {
        if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }.getOrDefault(false)) return Cleanup.DELETED
        return if (runCatching { requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).close() }.isSuccess)
            Cleanup.EMPTY else Cleanup.FAILED
    }
    fun discardNewDestination(context: Context, destination: Uri) {
        val app = context.applicationContext
        cancellationIo.execute {
            val cleanup = discardDestination(app, destination)
            if (cleanup != Cleanup.DELETED) Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(app, cleanupNote(cleanup), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun cleanupNote(cleanup: Cleanup): String = when (cleanup) {
        Cleanup.DELETED -> ""
        Cleanup.EMPTY -> "所选位置保留了一个空文件，请手动删除该未完成文件。"
        Cleanup.FAILED -> "目标位置未能清理未完成文件，请手动删除该文件。"
    }

    @Synchronized fun start(context: Context, id: String, destination: Uri): Boolean {
        if (current?.snapshot?.finished == false) return false
        require(destination.scheme == "content")
        val job = Job(id)
        current = job
        val app = context.applicationContext
        worker.execute { job.run(app, destination) }
        return true
    }

    internal class Job(val id: String) {
        private val control = CopyControl()
        val cancelled get() = control.cancelled
        @Volatile var snapshot = Snapshot(id, "正在核验已保存轨道"); private set
        @Synchronized fun cancel() {
            if (snapshot.finished || cancelled.get()) return
            control.cancel()
            snapshot = snapshot.copy(stage = "正在取消，等待当前读写结束", percent = null, cancelling = true)
        }
        @Synchronized internal fun progress(stage: String, percent: Int?, details: String = snapshot.details) {
            if (snapshot.finished || cancelled.get()) return
            snapshot = Snapshot(id, stage, percent, details)
        }
        @Synchronized internal fun finishSuccess(bytes: Long): Boolean {
            if (cancelled.get()) return false
            snapshot = snapshot.copy(stage = "已合并导出 MP4", percent = 100, bytes = bytes, finished = true)
            return true
        }
        @Synchronized private fun finishFailure(code: String, cleanup: Cleanup) {
            snapshot = snapshot.copy(stage = if (code == "EXPORT_CANCELLED") "已取消合并导出" else "合并导出未完成",
                percent = null, error = code, finished = true,
                details = snapshot.details + cleanupNote(cleanup).let { if (it.isEmpty()) "" else "\n$it" })
        }
        fun run(app: Context, destination: Uri) {
            var temporary: File? = null
            var reference: java.io.Closeable? = null
            val result = runCatching {
                checkCancelled(cancelled)
                val source = MediaOfflineDownloads.adaptiveExportSource(app, id)
                reference = source.reference
                val directory = File(app.cacheDir, "media_merge_exports").apply { mkdirs() }
                // This directory is private to the single serial exporter. Recover abandoned scratch files.
                directory.listFiles()?.filter { it.isFile && it.name.startsWith("merge-") && it.extension == "mp4" }
                    ?.forEach { it.delete() }
                val needed = source.download.bytesDownloaded.coerceAtLeast(1L)
                if (StatFs(directory.absolutePath).availableBytes < needed + needed / 4 + 32L * 1024 * 1024)
                    throw MediaTransferException("LOW_SPACE")
                val file = File.createTempFile("merge-", ".mp4", directory)
                temporary = file
                transmux(app, source.download.request.toMediaItem(), source.dataSourceFactory, file, cancelled) { stage, percent, details ->
                    progress(stage, percent, details)
                }
                checkCancelled(cancelled)
                if (file.length() <= 0) throw MediaTransferException("EXPORT_EMPTY")
                progress("正在写入所选位置", 0)
                copyFile(file, control, {
                    app.contentResolver.openOutputStream(destination, "wt") ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
                }) { percent -> progress("正在写入所选位置", percent) }
            }
            runCatching { temporary?.delete() }
            runCatching { reference?.close() }
            val failure = result.exceptionOrNull() ?: if (finishSuccess(result.getOrThrow())) null else MediaTransferException("EXPORT_CANCELLED")
            if (failure != null) {
                // ACTION_CREATE_DOCUMENT supplied a newly created destination. Distinguish deletion from truncation.
                val cleanup = discardDestination(app, destination)
                finishFailure(errorCode(failure, cancelled.get()), cleanup)
            }
        }
    }

    internal class CopyControl {
        val cancelled = AtomicBoolean()
        @Volatile var output: java.io.OutputStream? = null
        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            output?.let { stream -> cancellationIo.execute { runCatching { stream.close() } } }
        }
    }
    internal fun copyFile(file: File, control: CopyControl, open: () -> java.io.OutputStream,
                          progress: (Int) -> Unit = {}): Long {
        checkCancelled(control.cancelled)
        var bytes = 0L
        val length = file.length()
        if (length <= 0) throw MediaTransferException("EXPORT_EMPTY")
        try {
            open().also { control.output = it }.use { sink -> file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled(control.cancelled)
                    val count = input.read(buffer)
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    bytes += count
                    progress(((bytes * 100) / length).toInt().coerceIn(0, 100))
                }
                sink.flush()
            } }
            checkCancelled(control.cancelled)
            if (bytes != length) throw MediaTransferException("EXPORT_INCOMPLETE")
            return bytes
        } finally { control.output = null }
    }

    internal data class ChosenTrack(val group: Tracks.Group, val index: Int) { val format: Format get() = group.getTrackFormat(index) }
    internal data class Plan(val video: ChosenTrack?, val audio: ChosenTrack?) {
        val details: String get() = listOfNotNull(
            video?.format?.let { if (it.width > 0 && it.height > 0) "${it.width}×${it.height}" else "视频" },
            audio?.format?.let { "音轨：${it.language?.takeUnless { language -> language == "und" }.orEmpty().ifBlank { "默认" }}" }
        ).joinToString(" · ") + " · 原画质封装（不含字幕）"
    }

    /** Choose only among the DownloadRequest's frozen, already-saved tracks. */
    internal fun plan(tracks: Tracks): Plan {
        val all = tracks.groups.flatMap { group -> (0 until group.length).map { ChosenTrack(group, it) } }
        if (all.any { it.format.drmInitData != null }) throw MediaTransferException("DRM_UNSUPPORTED")
        val video = all.filter { it.group.type == C.TRACK_TYPE_VIDEO }
            .maxWithOrNull(compareBy<ChosenTrack> { it.format.height }.thenBy { it.format.bitrate })
        val audio = all.filter { it.group.type == C.TRACK_TYPE_AUDIO }
            .firstOrNull { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
            ?: all.firstOrNull { it.group.type == C.TRACK_TYPE_AUDIO }
        if (video == null && audio == null) throw MediaTransferException("TRACKS_UNAVAILABLE")
        val muxer = InAppMp4Muxer.Factory()
        listOfNotNull(video, audio).forEach {
            if (it.format.sampleMimeType !in muxer.getSupportedSampleMimeTypes(it.group.type))
                throw MediaTransferException("EXPORT_CODEC_UNSUPPORTED")
        }
        return Plan(video, audio)
    }

    /** Worker-thread blocking wrapper; all Media3 access is confined to its own Looper. */
    internal fun transmux(context: Context, item: MediaItem, dataSources: DataSource.Factory, output: File,
                          cancelled: AtomicBoolean = AtomicBoolean(),
                          progress: (String, Int?, String) -> Unit = { _, _, _ -> }): ExportResult {
        checkCancelled(cancelled)
        val expectedDurationUs = validateManifest(item, dataSources, cancelled)
        val thread = HandlerThread("MediaMergeSamples").apply { start() }
        val handler = Handler(thread.looper)
        val completed = CountDownLatch(1)
        var result: Result<ExportResult>? = null
        var helper: DownloadHelper? = null
        var transformer: Transformer? = null
        var chosen: Plan? = null
        fun finish(value: Result<ExportResult>) {
            if (result != null) return
            result = value
            helper?.release(); helper = null
            completed.countDown()
        }
        handler.post {
            runCatching {
                val renderers = RenderersFactory { _, _, _, _, _ -> arrayOf(CapabilityRenderer(C.TRACK_TYPE_VIDEO), CapabilityRenderer(C.TRACK_TYPE_AUDIO)) }
                helper = DownloadHelper.Factory().setRenderersFactory(renderers).setDataSourceFactory(dataSources).create(item)
                helper!!.prepare(object : DownloadHelper.Callback {
                    override fun onPrepared(prepared: DownloadHelper, tracksInfoAvailable: Boolean) {
                        runCatching {
                            checkCancelled(cancelled)
                            if (!tracksInfoAvailable) throw MediaTransferException("TRACKS_UNAVAILABLE")
                            if (prepared.periodCount != 1) throw MediaTransferException("EXPORT_TIMELINE_UNSUPPORTED")
                            val plan = plan(prepared.getTracks(0)); chosen = plan
                            prepared.release(); helper = null
                            val selector = TrackSelector.Factory { ctx -> DefaultTrackSelector(ctx).apply {
                                val parameters = buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    .setConstrainAudioChannelCountToDeviceCapabilities(false)
                                listOfNotNull(plan.video, plan.audio).forEach {
                                    parameters.setOverrideForType(TrackSelectionOverride(it.group.mediaTrackGroup, it.index))
                                }
                                setParameters(parameters)
                            } }
                            val assetLoader = ExoPlayerAssetLoader.Factory(context, NoCodecs, Clock.DEFAULT,
                                DefaultMediaSourceFactory(context).setDataSourceFactory(dataSources), selector, null, null)
                            transformer = Transformer.Builder(context).setLooper(thread.looper)
                                .setAssetLoaderFactory(assetLoader).setEncoderFactory(NoCodecs)
                                .setMuxerFactory(InAppMp4Muxer.Factory())
                                .addListener(object : Transformer.Listener {
                                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                        val checked = runCatching {
                                            if ((plan.video != null && exportResult.videoMimeType == null) ||
                                                (plan.audio != null && exportResult.audioMimeType == null) || exportResult.durationMs <= 0 ||
                                                kotlin.math.abs(exportResult.durationMs * 1000 - expectedDurationUs) > maxOf(2_000_000L, expectedDurationUs / 100))
                                                throw MediaTransferException("EXPORT_INCOMPLETE")
                                            exportResult
                                        }
                                        finish(checked)
                                    }
                                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                        finish(Result.failure(exportException))
                                    }
                                }).build()
                            transformer!!.start(EditedMediaItem.Builder(item).build(), output.absolutePath)
                        }.onFailure { finish(Result.failure(it)) }
                    }
                    override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                        finish(Result.failure(if (e is DownloadHelper.LiveContentUnsupportedException) MediaTransferException("NOT_VOD") else e))
                    }
                })
            }.onFailure { finish(Result.failure(it)) }
        }
        try {
            val started = System.nanoTime()
            while (!completed.await(250, TimeUnit.MILLISECONDS)) {
                checkCancelled(cancelled)
                if (System.nanoTime() - started > TimeUnit.HOURS.toNanos(2)) throw MediaTransferException("EXPORT_TIMEOUT")
                handler.post {
                    val holder = ProgressHolder()
                    val state = transformer?.getProgress(holder)
                    progress(if (transformer == null) "正在核验已保存轨道" else "正在合并音视频分片",
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else null, chosen?.details.orEmpty())
                }
            }
            checkCancelled(cancelled)
            return checkNotNull(result).getOrThrow()
        } finally {
            val stopped = CountDownLatch(1)
            handler.post {
                runCatching { transformer?.cancel() }
                runCatching { helper?.release() }
                stopped.countDown()
            }
            stopped.await(15, TimeUnit.SECONDS)
            thread.quitSafely()
            thread.join(15_000)
        }
    }

    /** Validate cached manifests and standard AES-128 keys before the sample-only pipeline. */
    internal fun validateManifest(item: MediaItem, sources: DataSource.Factory, cancelled: AtomicBoolean = AtomicBoolean()): Long {
        val config = requireNotNull(item.localConfiguration)
        data class CachedManifest(val uri: Uri, val bytes: ByteArray)
        fun manifest(uri: Uri): CachedManifest {
            checkCancelled(cancelled)
            val source = sources.createDataSource()
            return DataSourceInputStream(source, DataSpec.Builder().setUri(uri).build()).use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    checkCancelled(cancelled)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 4 * 1024 * 1024) throw MediaTransferException("EXPORT_TIMELINE_UNSUPPORTED")
                    output.write(buffer, 0, count)
                }
                // CacheDataSource restores the final redirect URI from its persisted metadata.
                // Relative keys, renditions and segments must use that same base as Media3 playback.
                CachedManifest(source.uri ?: uri, output.toByteArray())
            }
        }
        if (config.mimeType == MimeTypes.APPLICATION_MPD) {
            val cached = manifest(config.uri)
            val parsed = DashManifestParser().parse(cached.uri, ByteArrayInputStream(cached.bytes)).copy(config.streamKeys)
            if (parsed.dynamic) throw MediaTransferException("NOT_VOD")
            if (parsed.periodCount != 1 || parsed.durationMs <= 0) throw MediaTransferException("EXPORT_TIMELINE_UNSUPPORTED")
            if (parsed.getPeriod(0).adaptationSets.any { set -> set.representations.any { it.format.drmInitData != null } })
                throw MediaTransferException("DRM_UNSUPPORTED")
            return parsed.durationMs * 1000
        }
        val parser = HlsPlaylistParser()
        val rootManifest = manifest(config.uri)
        val rootInspection = MediaHlsAes128Policy.inspect(rootManifest.uri.toString(), rootManifest.bytes.toString(Charsets.UTF_8))
        val root = parser.parse(rootManifest.uri, ByteArrayInputStream(rootManifest.bytes))
        val playlists = if (root is HlsMediaPlaylist) listOf(root to rootInspection) else {
            val master = (root as HlsMultivariantPlaylist).copy(config.streamKeys)
            if (master.sessionKeyDrmInitData.isNotEmpty()) throw MediaTransferException("DRM_UNSUPPORTED")
            (master.variants.map { it.url } + master.audios.mapNotNull { it.url }).distinct().map { uri ->
                val child = manifest(uri)
                val inspected = MediaHlsAes128Policy.inspect(child.uri.toString(), child.bytes.toString(Charsets.UTF_8))
                // A supported standalone media playlist does not authorize an encrypted master layout.
                if (inspected.encrypted) throw MediaTransferException("AES128_LAYOUT_UNSUPPORTED")
                val playlist = parser.parse(child.uri, ByteArrayInputStream(child.bytes)) as? HlsMediaPlaylist
                    ?: throw MediaTransferException("EXPORT_TIMELINE_UNSUPPORTED")
                playlist to inspected
            }
        }
        if (playlists.isEmpty()) throw MediaTransferException("TRACKS_UNAVAILABLE")
        val usedKeys = linkedSetOf<String>()
        playlists.forEach { (playlist, inspected) ->
            if (!playlist.hasEndTag) throw MediaTransferException("NOT_VOD")
            if (playlist.protectionSchemes != null || playlist.segments.any { segment ->
                    segment.drmInitData != null || segment.initializationSegment?.drmInitData != null })
                throw MediaTransferException("DRM_UNSUPPORTED")
            if (playlist.segments.isEmpty() || playlist.durationUs <= 0 || playlist.segments.any { it.hasGapTag })
                throw MediaTransferException("OFFLINE_INCOMPLETE")
            if (playlist.segments.any { it.relativeDiscontinuitySequence > 0 }) throw MediaTransferException("EXPORT_TIMELINE_UNSUPPORTED")
            playlist.segments.forEach { segment ->
                listOfNotNull(segment.fullSegmentEncryptionKeyUri,
                    segment.initializationSegment?.fullSegmentEncryptionKeyUri).forEach { relative ->
                    val keyUri = UriUtil.resolveToUri(playlist.baseUri, relative).toString()
                    if (!inspected.encrypted || keyUri !in inspected.keyUris) throw MediaTransferException("AES128_MANIFEST_INVALID")
                    usedKeys.add(keyUri)
                }
            }
        }
        usedKeys.forEach { validateCachedKey(it.toUri(), sources, cancelled) }
        return playlists.maxOf { it.first.durationUs }
    }

    /** Read at most 17 bytes and demand EOF after byte 16; never log or export key material. */
    private fun validateCachedKey(uri: Uri, sources: DataSource.Factory, cancelled: AtomicBoolean) {
        val buffer = ByteArray(17)
        try {
            DataSourceInputStream(sources.createDataSource(), DataSpec.Builder().setUri(uri).build()).use { input ->
                var size = 0
                while (size < buffer.size) {
                    checkCancelled(cancelled)
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    if (count == 0) throw MediaTransferException("OFFLINE_INCOMPLETE")
                    size += count
                }
                if (size != 16) throw MediaTransferException("AES128_KEY_INVALID")
            }
        } catch (error: MediaTransferException) {
            throw error
        } catch (_: IOException) {
            throw MediaTransferException("OFFLINE_INCOMPLETE")
        } finally {
            buffer.fill(0)
        }
    }

    private fun checkCancelled(cancelled: AtomicBoolean) {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw MediaTransferException("EXPORT_CANCELLED")
    }
    internal fun errorCode(error: Throwable, cancelled: Boolean): String {
        if (cancelled) return "EXPORT_CANCELLED"
        var cause: Throwable? = error
        repeat(10) {
            if (cause is MediaTransferException) return (cause as MediaTransferException).detail
            if (cause?.message == "EXPORT_TRANSCODE_REQUIRED") return "EXPORT_CODEC_UNSUPPORTED"
            cause = cause?.cause
        }
        return "EXPORT_FAILED"
    }
    private class CapabilityRenderer(private val type: Int) : BaseRenderer(type) {
        override fun getName() = "ExportSamples$type"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
        override fun isReady() = true
        override fun isEnded() = false
    }
    /** A request to decode/encode fails explicitly; there is no hidden quality or battery cost. */
    internal object NoCodecs : Codec.EncoderFactory, Codec.DecoderFactory {
        private fun unsupported(): Nothing = throw UnsupportedOperationException("EXPORT_TRANSCODE_REQUIRED")
        override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec = unsupported()
        override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec = unsupported()
        override fun createForAudioDecoding(format: Format, logSessionId: LogSessionId?): Codec = unsupported()
        override fun createForVideoDecoding(format: Format, outputSurface: Surface, requestSdrToneMapping: Boolean, logSessionId: LogSessionId?): Codec = unsupported()
    }
}
