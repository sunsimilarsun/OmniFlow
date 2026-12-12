package dev.omniflow.omniflow

import java.security.MessageDigest
import java.util.Locale

/** One identity for play, persistent download and cache. Signed query parameters stay intact. */
object MediaResourceIdentity {
    fun id(url: String, headers: Map<String, String> = emptyMap()): String {
        val clean = MediaSourcePolicy.safeHeaders(url, headers)
        val context = clean.entries.sortedBy { it.key.lowercase(Locale.ROOT) }
            .joinToString("\n") { it.key.lowercase(Locale.ROOT) + ":" + it.value }
        return sha256(url + "\u0000" + context)
    }

    fun key(resourceId: String, resourceUrl: String): String = resourceId + ":" + sha256(resourceUrl)
    fun owner(key: String): String? = key.substringBefore(':').takeIf {
        it.length == 64 && it.all { c -> c in 'a'..'f' || c in '0'..'9' }
    }

    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Only fixed, public reason codes cross the engine/UI boundary. Never append a URL or cause. */
class MediaTransferException(val reason: String, val detail: String = reason) : java.io.IOException(reason)

object MediaRepresentationPolicy {
    data class Version(val etag: String = "", val modified: String = "", val length: Long = -1, val responseDate: String = "") {
        val strongEtag: String? get() = etag.takeIf { it.isNotBlank() && !it.startsWith("W/") }
        // RFC 9110 8.8.2.2: a client can use Last-Modified as a strong validator only
        // when the stored Date is at least 60 seconds later. Weak ETags are not If-Range validators.
        val validator: String? get() = strongEtag ?: modified.takeIf {
            val changedAt = httpDate(it)
            val respondedAt = httpDate(responseDate)
            changedAt != null && respondedAt != null && respondedAt - changedAt >= 60_000
        }
    }
    private fun httpDate(value: String): Long? {
        val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            isLenient = false; timeZone = java.util.TimeZone.getTimeZone("GMT")
        }
        val position = java.text.ParsePosition(0)
        return format.parse(value, position)?.time?.takeIf { position.index == value.length }
    }
    fun changed(saved: Version, current: Version): Boolean =
        (saved.etag.isNotBlank() && current.etag.isNotBlank() && saved.etag != current.etag) ||
        (saved.modified.isNotBlank() && current.modified.isNotBlank() && saved.modified != current.modified) ||
        (saved.length >= 0 && current.length >= 0 && saved.length != current.length)

    /** Public fixed codes explain why a new response cannot be joined to existing bytes. */
    fun reuseIssue(saved: Version, current: Version): String? = when {
        saved.length >= 0 && current.length >= 0 && saved.length != current.length -> "CONTENT_LENGTH_CHANGED"
        saved.strongEtag != null -> when {
            current.strongEtag == null -> "VALIDATOR_MISSING"
            saved.strongEtag != current.strongEtag -> "CONTENT_ETAG_CHANGED"
            else -> null // A matching strong ETag takes precedence over changed Last-Modified text.
        }
        saved.validator == null -> if (saved.modified.isNotBlank()) "VALIDATOR_WEAK_DATE" else "VALIDATOR_ABSENT"
        current.modified.isBlank() -> "VALIDATOR_MISSING"
        saved.modified != current.modified -> "CONTENT_DATE_CHANGED"
        else -> null
    }
    fun failureReason(issue: String): String = if (issue.startsWith("CONTENT_")) "CONTENT_CHANGED" else "UNVERIFIABLE_RESUME"
    fun reuseFailure(saved: Version, current: Version): String? = reuseIssue(saved, current)?.let(::failureReason)

    fun validRange(contentRange: String?, position: Long, requestedLength: Long): Boolean {
        val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|[*])", RegexOption.IGNORE_CASE)
            .matchEntire(contentRange.orEmpty()) ?: return false
        val start = match.groupValues[1].toLongOrNull() ?: return false
        val end = match.groupValues[2].toLongOrNull() ?: return false
        val total = match.groupValues[3].toLongOrNull()
        if (start != position || end < start || (total != null && end >= total) || end - start == Long.MAX_VALUE) return false
        if (requestedLength > 0 && position > Long.MAX_VALUE - requestedLength) return false
        val requestedEnd = if (requestedLength > 0) position + requestedLength - 1 else total?.minus(1) ?: end
        return end == minOf(requestedEnd, total?.minus(1) ?: Long.MAX_VALUE)
    }

    fun totalLength(status: Int, contentRange: String?, contentLength: String?): Long {
        if (status == 206) return contentRange?.substringAfterLast('/')?.toLongOrNull() ?: -1
        return contentLength?.toLongOrNull()?.takeIf { it >= 0 } ?: -1
    }
}
