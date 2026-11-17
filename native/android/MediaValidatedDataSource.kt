package dev.omniflow.omniflow

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Validators are checked before new bytes reach the cache; changed versions never get appended. */
@OptIn(UnstableApi::class)
internal class MediaValidatedDataSource(
    private val upstream: HttpDataSource,
    private val cache: Cache,
    private val resourceId: String,
    private val rootUrl: String,
    private val headers: Map<String, String>,
    private val beforeOpen: () -> Unit,
    private val onFailure: (String) -> Unit
) : DataSource {
    companion object {
        private const val ETAG = "custom_media_etag"
        private const val MODIFIED = "custom_media_modified"
        private const val RESPONSE_DATE = "custom_media_response_date"
        private val validatedInProcess = ConcurrentHashMap.newKeySet<String>()
    }
    private var remaining = C.LENGTH_UNSET.toLong()
    private var budgetBytes = 0L
    private var budgetCheckedAtMs = 0L
    /** Only adaptive segment sources opt in; ordinary progressive Range rules stay unchanged. */
    internal var allowSequentialResume = false

    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    private fun fail(reason: String, detail: String = reason): Nothing {
        onFailure(detail)
        throw MediaTransferException(reason, detail)
    }

    override fun open(dataSpec: DataSpec): Long {
        try { beforeOpen() } catch (error: MediaTransferException) { fail(error.reason, error.detail) }
        budgetBytes = 0
        budgetCheckedAtMs = android.os.SystemClock.elapsedRealtime()
        val url = MediaSourcePolicy.safeHttpUrl(dataSpec.uri.toString())
            ?: fail("UNSUPPORTED_URI")
        val key = MediaResourceIdentity.key(resourceId, url)
        val metadata = cache.getContentMetadata(key)
        if (dataSpec.position > 0 && metadata.get("custom_media_no_range", 0L) == 1L && !allowSequentialResume)
            fail("RANGE_UNSUPPORTED")
        val saved = MediaRepresentationPolicy.Version(metadata.get(ETAG, "").orEmpty(),
            metadata.get(MODIFIED, "").orEmpty(), ContentMetadata.getContentLength(metadata), metadata.get(RESPONSE_DATE, "").orEmpty())
        val oldBytes = cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())
        if (oldBytes > 0 && key !in validatedInProcess && saved.validator == null)
            fail("UNVERIFIABLE_RESUME", if (saved.modified.isBlank()) "VALIDATOR_ABSENT" else "VALIDATOR_WEAK_DATE")
        val scoped = if (MediaSourcePolicy.sameOrigin(rootUrl, url))
            MediaSourcePolicy.safeHeaders(url, headers) else emptyMap()
        val requestHeaders = scoped.toMutableMap()
        // Do not trust arbitrary headers attached to a DataSpec/manifest.
        if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else
                (dataSpec.position + dataSpec.length - 1).toString()
            requestHeaders["Range"] = "bytes=${dataSpec.position}-$end"
            saved.validator?.let { requestHeaders["If-Range"] = it }
        }
        requestHeaders["Accept-Encoding"] = "identity"
        // DefaultHttpDataSource otherwise skips position bytes BEFORE returning open() on HTTP 200.
        // Pass an explicit Range header with a zero-position, unbounded upstream DataSpec so that
        // we can reject ignored/changed ranges before reading a single response-body byte.
        val checked = dataSpec.buildUpon().setPosition(0).setLength(C.LENGTH_UNSET.toLong())
            .setHttpRequestHeaders(requestHeaders).build()
        try {
            val result = upstream.open(checked)
            val response = upstream.responseHeaders
            fun header(name: String) = response.entries.firstOrNull {
                it.key.equals(name, true)
            }?.value?.firstOrNull()
            val status = upstream.responseCode
            val current = MediaRepresentationPolicy.Version(
                header("ETag").orEmpty().takeIf { it.length <= 512 }.orEmpty(), header("Last-Modified").orEmpty().takeIf { it.length <= 128 }.orEmpty(),
                MediaRepresentationPolicy.totalLength(status, header("Content-Range"), header("Content-Length")),
                header("Date").orEmpty().take(128))
            if (header("Content-Encoding")?.let { !it.equals("identity", true) } == true)
                fail("HTTP_ENCODING_UNSUPPORTED")
            if (oldBytes > 0) {
                if (saved.validator != null) {
                    MediaRepresentationPolicy.reuseIssue(saved, current)?.let { fail(MediaRepresentationPolicy.failureReason(it), it) }
                } else {
                    // Preserve the in-process, validator-free path only when neither response
                    // claims a validator. New validators cannot authorize already cached bytes.
                    if (current.validator != null) fail("UNVERIFIABLE_RESUME", "VALIDATOR_ADDED")
                    if (MediaRepresentationPolicy.changed(saved, current)) fail("CONTENT_CHANGED")
                }
            }
            val priorTarget = ContentMetadata.getRedirectedUri(metadata)?.toString() ?: url
            if (oldBytes > 0 && upstream.uri?.toString()?.let { it != priorTarget } == true)
                fail("UNVERIFIABLE_RESUME", "REDIRECT_CHANGED")
            val sequential = status == 200 && dataSpec.position > 0 && allowSequentialResume && oldBytes > 0 &&
                dataSpec.position <= 8L * 1024 * 1024 && saved.validator != null && current.length >= dataSpec.position &&
                MediaRepresentationPolicy.reuseIssue(saved, current) == null
            if (dataSpec.position > 0 && status == 200 && !sequential) fail("RANGE_UNSUPPORTED")
            if (status == 200 && metadata.get("custom_media_range", 0L) == 1L &&
                dataSpec.length in 1..MediaBoundedCache.BLOCK_BYTES && !sequential) fail("RANGE_UNSUPPORTED")
            if (status == 206 && !MediaRepresentationPolicy.validRange(
                    header("Content-Range"), dataSpec.position, dataSpec.length)) fail("INVALID_CONTENT_RANGE")
            val rangeLength = if (status == 206) header("Content-Range")?.let {
                val interval = it.substringAfter(' ').substringBefore('/').split('-')
                interval[1].toLong() - interval[0].toLong() + 1
            } else null
            if (rangeLength != null && header("Content-Length")?.let { it.toLongOrNull() != rangeLength } == true)
                fail("INVALID_CONTENT_RANGE")
            if (sequential) {
                // Validation above precedes consuming any body. A server may legitimately send the
                // same whole HLS segment instead of Range; discard its verified prefix, never append it.
                val discard = ByteArray(32 * 1024); var skipped = 0L
                while (skipped < dataSpec.position) {
                    beforeOpen()
                    val count = upstream.read(discard, 0, minOf(discard.size.toLong(), dataSpec.position - skipped).toInt())
                    if (count == C.RESULT_END_OF_INPUT) fail("NETWORK_ERROR")
                    skipped += count
                }
            }
            val mutations = ContentMetadataMutations()
            if (status == 206) mutations.set("custom_media_range", 1L)
            else if (status == 200 && dataSpec.length > 0)
                mutations.set("custom_media_no_range", 1L)
            if (current.etag.isNotBlank()) mutations.set(ETAG, current.etag)
            if (current.modified.isNotBlank()) mutations.set(MODIFIED, current.modified)
            if (current.responseDate.isNotBlank()) mutations.set(RESPONSE_DATE, current.responseDate)
            if (current.length >= 0) ContentMetadataMutations.setContentLength(mutations, current.length)
            ContentMetadataMutations.setRedirectedUri(mutations, upstream.uri?.takeIf { it.toString() != url })
            cache.applyContentMetadataMutations(key, mutations)
            validatedInProcess.add(key)
            val available = if (sequential) current.length - dataSpec.position else result
            remaining = rangeLength ?: if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else
                if (available == C.LENGTH_UNSET.toLong()) dataSpec.length else minOf(available, dataSpec.length)
            return remaining
        } catch (error: HttpDataSource.InvalidResponseCodeException) {
            val actualTarget = upstream.uri?.toString()
            runCatching { upstream.close() }
            fun errorHeader(name: String) = error.headerFields.entries.firstOrNull { it.key.equals(name, true) }
                ?.value?.firstOrNull()
            val range = errorHeader("Content-Range").orEmpty()
            val total = Regex("bytes [*]/([0-9]+)", RegexOption.IGNORE_CASE).matchEntire(range)
                ?.groupValues?.get(1)?.toLongOrNull()
            if (error.responseCode == 416 && total != null && saved.length >= 0 && total != saved.length)
                fail("CONTENT_CHANGED")
            val sameValidator = when {
                saved.etag.isNotBlank() && !saved.etag.startsWith("W/") -> errorHeader("ETag") == saved.etag
                saved.modified.isNotBlank() -> errorHeader("Last-Modified") == saved.modified
                else -> false
            }
            val sameTarget = actualTarget != null && actualTarget == (ContentMetadata.getRedirectedUri(metadata)?.toString() ?: url)
            if (error.responseCode == 416 && total == dataSpec.position && total == saved.length &&
                sameValidator && sameTarget) {
                remaining = 0
                return 0
            }
            fail(when (error.responseCode) {
                401, 403, 404, 410 -> "AUTH_REFRESH_REQUIRED"
                416 -> "RANGE_NOT_SATISFIABLE"
                else -> "HTTP_ERROR"
            })
        } catch (error: MediaTransferException) {
            runCatching { upstream.close() }
            throw error
        } catch (error: IOException) {
            runCatching { upstream.close() }
            val reason = MediaPlaybackAddressPolicy.reason(error)?.code ?: "NETWORK_ERROR"
            onFailure(reason)
            throw MediaTransferException(reason)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        if (length == 0) 0
        else if (remaining == 0L) C.RESULT_END_OF_INPUT
        else {
            // A buffered player may stop consuming bytes while paused. Only the HTTP adapter's
            // blocking-read timeout measures network failure; elapsed consumer idle time does not.
            val count = upstream.read(buffer, offset,
                if (remaining < 0) length else minOf(length.toLong(), remaining).toInt())
            if (count == C.RESULT_END_OF_INPUT && remaining > 0) throw MediaTransferException("NETWORK_ERROR")
            if (count > 0) {
                if (remaining >= 0) remaining -= count
                budgetBytes += count
                val now = android.os.SystemClock.elapsedRealtime()
                if (budgetBytes >= MediaBoundedCache.BLOCK_BYTES || now - budgetCheckedAtMs >= 500) {
                    beforeOpen()
                    budgetBytes = 0
                    budgetCheckedAtMs = now
                }
            }
            count
        }
    } catch (error: MediaTransferException) {
        onFailure(error.detail)
        throw error
    } catch (error: IOException) {
        val reason = MediaPlaybackAddressPolicy.reason(error)?.code ?: "NETWORK_ERROR"
        onFailure(reason)
        throw MediaTransferException(reason)
    }

    override fun close() {
        try { upstream.close() } catch (_: IOException) { throw MediaTransferException("NETWORK_ERROR") }
        finally { remaining = C.LENGTH_UNSET.toLong() }
    }
}
