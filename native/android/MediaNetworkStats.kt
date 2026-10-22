package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicLong

/** Anonymous in-process diagnostics. No URLs, request headers or query strings recorded. */
@OptIn(UnstableApi::class)
object MediaNetworkStats {
    enum class Role { PLAYER, DOWNLOAD }
    private val playbackBytes = AtomicLong()
    private val downloadBytes = AtomicLong()
    private val playerCacheBytes = AtomicLong()

    data class Snapshot(val playerNetwork: Long, val downloadNetwork: Long,
                        val playerCacheRead: Long)

    fun snapshot(): Snapshot =
        Snapshot(playbackBytes.get(), downloadBytes.get(), playerCacheBytes.get())

    fun record(role: Role, bytes: Int, isNetwork: Boolean) {
        if (!isNetwork || bytes <= 0) return
        (if (role == Role.PLAYER) playbackBytes else downloadBytes).addAndGet(bytes.toLong())
    }

    fun cachedRead(bytes: Long) {
        if (bytes > 0) playerCacheBytes.addAndGet(bytes)
    }

    fun listener(role: Role): TransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec,
                                            isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec,
                                     isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec,
                                        isNetwork: Boolean, bytesTransferred: Int) {
            record(role, bytesTransferred, isNetwork)
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec,
                                   isNetwork: Boolean) = Unit
    }
}
