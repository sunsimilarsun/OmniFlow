package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.security.MessageDigest
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * B4.2b anonymized in-process counters. Tracks actual network TRANSFER bytes,
 * not a media duration, download completion estimate, or raw HTTP logs.
 *
 * Only SHA-256 URI+scoped Referer hashes and bounded byte ranges are retained.
 * This is an estimate: redirects, live media, encrypted variants and evicted
 * history can make overlap differ from objectively wasted network bandwidth.
 */
@OptIn(UnstableApi::class)
object MediaNetworkStats {
    enum class Role { PLAYER, DOWNLOAD }
    private val playbackBytes = AtomicLong()
    private val downloadBytes = AtomicLong()
    private val playerCacheBytes = AtomicLong()
    private val suspectedOverlapBytes = AtomicLong()
    private val trackedRequests = AtomicLong()

    data class Snapshot(
        val playerNetwork: Long,
        val downloadNetwork: Long,
        val playerCacheRead: Long,
        val suspectedOverlap: Long,
        val trackedNetworkRequests: Long,
        val retainedResourceHashes: Int
    )

    fun snapshot(): Snapshot = Snapshot(
        playbackBytes.get(), downloadBytes.get(), playerCacheBytes.get(),
        suspectedOverlapBytes.get(), trackedRequests.get(),
        MediaRangeOverlapLedger.retainedResourceCount()
    )

    /**
     * Clear only ephemeral diagnostic counters. No download task, metadata,
     * network header, index or cache span is modified by this action.
     */
    fun resetCounters() {
        playbackBytes.set(0)
        downloadBytes.set(0)
        playerCacheBytes.set(0)
        suspectedOverlapBytes.set(0)
        trackedRequests.set(0)
        MediaRangeOverlapLedger.reset()
    }

    fun record(role: Role, bytes: Int, isNetwork: Boolean) {
        if (!isNetwork || bytes <= 0) return
        (if (role == Role.PLAYER) playbackBytes else downloadBytes)
            .addAndGet(bytes.toLong())
    }

    fun cachedRead(bytes: Long) {
        if (bytes > 0) playerCacheBytes.addAndGet(bytes)
    }

    /** Never persist the original URI or optional HTTPS-origin Referer. */
    private fun opaqueKey(dataSpec: DataSpec): String {
        val referer = dataSpec.httpRequestHeaders.entries.firstOrNull {
            it.key.equals("referer", ignoreCase = true)
        }?.value.orEmpty()
        val secret = dataSpec.uri.toString() + "|" + referer
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private data class NetworkTransfer(val opaqueKey: String, var nextByte: Long)

    fun listener(role: Role): TransferListener = object : TransferListener {
        private val active = IdentityHashMap<DataSource, NetworkTransfer>()

        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec,
                                            isNetwork: Boolean) = Unit

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec,
                                     isNetwork: Boolean) {
            if (!isNetwork) return
            trackedRequests.incrementAndGet()
            // The validated HTTP adapter uses an explicit Range header to avoid DefaultHttp's
            // automatic prefix discard on HTTP 200. Preserve the logical position in diagnostics.
            val requestStart = dataSpec.httpRequestHeaders.entries.firstOrNull {
                it.key.equals("Range", true)
            }?.value?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: dataSpec.position
            val session = if (requestStart < 0) null else NetworkTransfer(opaqueKey(dataSpec), requestStart)
            synchronized(active) {
                if (session != null) active[source] = session
                else active.remove(source)
            }
        }

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec,
                                        isNetwork: Boolean, bytesTransferred: Int) {
            record(role, bytesTransferred, isNetwork)
            if (!isNetwork || bytesTransferred <= 0) return
            val range = synchronized(active) {
                val tracked = active[source] ?: return@synchronized null
                val begin = tracked.nextByte
                if (begin > Long.MAX_VALUE - bytesTransferred) {
                    active.remove(source)
                    null
                } else {
                    tracked.nextByte += bytesTransferred.toLong()
                    tracked.opaqueKey to begin
                }
            } ?: return
            val overlap = MediaRangeOverlapLedger.record(
                if (role == Role.PLAYER) MediaRangeOverlapLedger.Role.PLAYER
                else MediaRangeOverlapLedger.Role.DOWNLOAD,
                range.first, range.second, bytesTransferred.toLong()
            )
            if (overlap > 0) suspectedOverlapBytes.addAndGet(overlap)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec,
                                   isNetwork: Boolean) {
            synchronized(active) { active.remove(source) }
        }
    }
}
