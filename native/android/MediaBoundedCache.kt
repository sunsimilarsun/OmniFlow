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
    companion object {
        const val BLOCK_BYTES = 256L * 1024
        const val INITIAL_BYTES = 4L * 1024
    }

    private fun bound(key: String, position: Long, length: Long): Long {
        // A probed non-Range progressive server must be read sequentially once.
        // Concurrent playback is explicitly refused until this download completes.
        val metadata = delegate.getContentMetadata(key)
        if (metadata.get("custom_media_range", 0L) != 1L ||
            metadata.get("custom_media_no_range", 0L) == 1L) return length
        // Extractors may read only the file header before seeking to a tail moov.
        // A full 256 KiB response can already be on the wire when they close it,
        // while CacheDataSource can commit only the bytes actually consumed.
        // Limit this first speculative response without draining it or holding
        // up the seek. Sequential reads switch to the normal block immediately.
        val maximum = if (position == 0L) INITIAL_BYTES else BLOCK_BYTES
        return if (length == C.LENGTH_UNSET.toLong()) maximum else minOf(length, maximum)
    }

    override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
        delegate.startReadWrite(key, position, bound(key, position, length))

    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
        delegate.startReadWriteNonBlocking(key, position, bound(key, position, length))
}
