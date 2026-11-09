package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan

/**
 * Delegates storage to the sole SimpleCache. Bounds the actual writable hole lock,
 * not only CacheDataSink's output-file size. Media3 CacheDataSource commits/closes
 * each bounded hole and opens the next one itself, preserving DataSource EOF semantics.
 * A seek beyond the current hole can acquire an independent lock immediately.
 */
@OptIn(UnstableApi::class)
internal class MediaBoundedCache(private val delegate: Cache) : Cache by delegate {
    companion object { const val BLOCK_BYTES = 256L * 1024 }

    private fun bound(key: String, length: Long): Long {
        // A probed non-Range progressive server must be read sequentially once.
        // Concurrent playback is explicitly refused until this download completes.
        val metadata = delegate.getContentMetadata(key)
        if (metadata.get("custom_media_range", 0L) != 1L ||
            metadata.get("custom_media_no_range", 0L) == 1L) return length
        return if (length == C.LENGTH_UNSET.toLong()) BLOCK_BYTES else minOf(length, BLOCK_BYTES)
    }

    override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
        delegate.startReadWrite(key, position, bound(key, length))

    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
        delegate.startReadWriteNonBlocking(key, position, bound(key, length))
}
