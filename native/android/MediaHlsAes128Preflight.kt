package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException

/** IO-only validation through the same private cache used by DownloadHelper and HlsDownloader. */
@OptIn(UnstableApi::class)
internal object MediaHlsAes128Preflight {
    private const val MAX_CLEAR_MANIFEST_BYTES = 2 * 1024 * 1024
    private const val MAX_CHILD_MANIFESTS = 64

    fun validate(rootUrl: String, sources: DataSource.Factory,
                 completeResource: ((String) -> Boolean)? = null, cancelled: () -> Boolean = { false }): Boolean {
        val root = readManifest(rootUrl, sources, cancelled)
        val rootPlan = MediaHlsAes128Policy.inspect(root.first, root.second)
        if (rootPlan.kind == MediaHlsAes128Policy.Kind.MASTER) {
            if (rootPlan.childManifestUris.size > MAX_CHILD_MANIFESTS) throw MediaTransferException("AES128_LAYOUT_UNSUPPORTED")
            for (child in rootPlan.childManifestUris) {
                val content = readManifest(child, sources, cancelled)
                val childPlan = MediaHlsAes128Policy.inspect(content.first, content.second)
                if (childPlan.encrypted || childPlan.kind == MediaHlsAes128Policy.Kind.MASTER)
                    throw MediaTransferException("AES128_LAYOUT_UNSUPPORTED")
            }
            return false
        }
        for (key in rootPlan.keyUris) {
            if (key == rootUrl || key == root.first) throw MediaTransferException("AES128_MANIFEST_INVALID")
            val bytes = read(key, sources, 17, cancelled).second
            try { if (bytes.size != 16) throw MediaTransferException("AES128_KEY_INVALID") }
            finally { bytes.fill(0) }
        }
        if (rootPlan.encrypted && completeResource != null && rootPlan.segmentUris.any { !completeResource(it) })
            throw MediaTransferException("OFFLINE_INCOMPLETE")
        return rootPlan.encrypted
    }

    private fun readManifest(url: String, sources: DataSource.Factory, cancelled: () -> Boolean): Pair<String, String> {
        val (actual, bytes) = read(url, sources, MAX_CLEAR_MANIFEST_BYTES + 1, cancelled)
        if (bytes.size > MAX_CLEAR_MANIFEST_BYTES) throw MediaTransferException("AES128_MANIFEST_INVALID")
        return actual to bytes.toString(Charsets.UTF_8)
    }

    /** Full GET/cache read, no Range probe; 17 bytes are enough to reject every non-128-bit key. */
    private fun read(url: String, sources: DataSource.Factory, limit: Int,
                     cancelled: () -> Boolean): Pair<String, ByteArray> {
        if (cancelled()) throw InterruptedIOException("Media preparation cancelled")
        val source = sources.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            val actual = source.uri?.toString() ?: url
            val buffer = ByteArray(minOf(8192, limit))
            val output = ByteArrayOutputStream(minOf(8192, limit))
            while (output.size() < limit) {
                if (cancelled()) throw InterruptedIOException("Media preparation cancelled")
                val count = source.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                if (count == C.RESULT_END_OF_INPUT) break
                if (count <= 0) throw MediaTransferException("AES128_MANIFEST_INVALID")
                output.write(buffer, 0, count)
            }
            return actual to output.toByteArray()
        } finally { source.close() }
    }
}
