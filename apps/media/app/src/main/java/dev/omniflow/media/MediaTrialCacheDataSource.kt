package dev.omniflow.media

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import dev.omniflow.omniflow.MediaAutoCache
import dev.omniflow.omniflow.MediaOfflineDownloads

/** Shared cache on its loader thread; a cache policy failure never removes compatible streaming. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MediaTrialCacheDataSource(private val app: Context,
    private val candidate: MediaTrialPlaybackContract.Candidate, private val direct: DataSource.Factory,
    namespace: String? = null) : DataSource {
    private val headers = candidate.requestContext?.headers.orEmpty()
    private val id = MediaAutoCache.identity(candidate.uri, headers)
    private val cacheNamespace = namespace ?: MediaOfflineDownloads.playbackCacheNamespace(app, id)
    private var source: DataSource? = null
    private var original: DataSpec? = null
    private var consumed = 0L
    private var streaming = false
    private val listeners = mutableListOf<TransferListener>()
    override fun addTransferListener(listener: TransferListener) { listeners.add(listener); source?.addTransferListener(listener) }
    override fun getUri() = source?.uri
    override fun getResponseHeaders() = source?.responseHeaders.orEmpty()
    override fun open(dataSpec: DataSpec): Long {
        original = dataSpec; consumed = 0; streaming = false
        return try {
            source = MediaOfflineDownloads.immediatePlaybackSource(app, candidate.uri, headers, id,
                MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType) in
                    setOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD),
                namespace = cacheNamespace).also { next -> listeners.forEach(next::addTransferListener) }
            source!!.open(dataSpec)
        } catch (error: Exception) { fallback(error) }
    }
    private fun fallback(error: Exception): Long {
        if (streaming) throw error
        runCatching { source?.close() }; source = null
        MediaAutoCache.reportPlaybackFallback(app, id, error)
        streaming = true
        val spec = checkNotNull(original)
        val remaining = if (spec.length == C.LENGTH_UNSET.toLong()) spec.length else spec.length - consumed
        if (remaining == 0L) return 0
        source = direct.createDataSource().also { next -> listeners.forEach(next::addTransferListener) }
        return source!!.open(spec.buildUpon().setPosition(spec.position + consumed).setLength(remaining).build())
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = try { source?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT }
        catch (error: Exception) { if (fallback(error) == 0L) C.RESULT_END_OF_INPUT else source!!.read(buffer, offset, length) }
        if (count > 0) consumed += count
        return count
    }
    override fun close() { try { source?.close() } finally { source = null; original = null } }
}
