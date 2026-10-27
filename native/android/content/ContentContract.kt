package dev.omniflow.omniflow.content

import java.net.URI
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** Pure B05 domain rules. No database, network, Android context or startup I/O. */
internal class ContentRejected(val code: String) : IllegalArgumentException(code)
internal enum class ContentKind { WEB, RSS, NOTE, AI_SUMMARY, FILE_REF, MEDIA_REF }
internal enum class BodyState { LINK_ONLY, EXTRACTED, USER_AUTHORED, GENERATED, UNAVAILABLE }
// Coverage is explicit: an RSS excerpt is never advertised as a full article.
internal enum class BodyCoverage { NONE, EXCERPT, FULL }
internal data class ContentTagName(val display: String, val normalized: String)
internal data class ContentDraft(
    val kind: ContentKind,
    val title: String,
    val body: String = "",
    val bodyState: BodyState,
    val coverage: BodyCoverage,
    val originUrl: String? = null,
    val sourceLabel: String = "",
    val tags: List<String> = emptyList(),
    val bodyFormat: String = "plain"
)
internal data class ValidatedContent(
    val kind: ContentKind, val title: String, val body: String,
    val bodyState: BodyState, val coverage: BodyCoverage,
    val originUrl: String?, val canonicalOriginUrl: String?, val sourceLabel: String,
    val tags: List<ContentTagName>, val bodyHash: String,
    val bodyFormat: String
)
internal data class ContentRecord(
    val itemId: String, val revision: Long, val createdAt: Long, val updatedAt: Long,
    val content: ValidatedContent, val readAt: Long? = null,
    val favorite: Boolean = false, val inboxPending: Boolean = false,
    val archivedAt: Long? = null, val deletedAt: Long? = null
)

internal object ContentContract {
    const val MAX_BODY_BYTES = 2 * 1024 * 1024
    const val MAX_URL_BYTES = 8192
    const val MAX_TAGS = 32
    private val uuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val ownerPattern = Regex("[a-z][a-z0-9_]{0,31}")
    private fun reject(code: String): Nothing = throw ContentRejected(code)

    fun requireUnicode(value: String) {
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            if (Character.isHighSurrogate(c)) {
                if (i >= value.length || !Character.isLowSurrogate(value[i++])) reject("INVALID_UNICODE")
            } else if (Character.isLowSurrogate(c)) reject("INVALID_UNICODE")
        }
    }

    private fun text(value: String, maxCodePoints: Int, code: String, multiline: Boolean = false): String {
        if (value.length > maxCodePoints * 2L) reject(code)
        requireUnicode(value)
        if (value.codePointCount(0, value.length) > maxCodePoints) reject(code)
        if (value.any { it.isISOControl() && !(multiline && it in "\n\r\t") }) reject("CONTROL_CHARACTER")
        return value
    }

    fun uuid(value: String): String {
        if (!uuidPattern.matches(value)) reject("INVALID_ITEM_ID")
        return UUID.fromString(value).toString()
    }

    fun sha256(value: String): String {
        requireUnicode(value)
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }

    /** Syntactic identity only; NOT an SSRF-safe HTTP transport validator. */
    fun canonicalUrl(raw: String): String {
        if (raw.length > MAX_URL_BYTES) reject("URL_TOO_LARGE")
        requireUnicode(raw)
        val value = raw.trim()
        if (value.toByteArray(Charsets.UTF_8).size > MAX_URL_BYTES) reject("URL_TOO_LARGE")
        if (value.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) reject("INVALID_URL")
        val uri = try { URI(value) } catch (_: Exception) { reject("INVALID_URL") }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") reject("UNSUPPORTED_URL_SCHEME")
        val host = uri.host?.takeIf { it.isNotBlank() } ?: reject("INVALID_URL_HOST")
        if (uri.rawUserInfo != null) reject("URL_CREDENTIALS_NOT_ALLOWED")
        if (uri.port !in -1..65535 || uri.port == 0 || uri.rawAuthority.endsWith(':')) reject("INVALID_URL_PORT")
        val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
        // Retain non-default raw port spelling, raw path, query and fragment exactly.
        val port = if (uri.port == -1 || defaultPort) "" else uri.rawAuthority.substring(host.length)
        return "$scheme://${host.lowercase(Locale.ROOT)}$port${uri.rawPath.orEmpty()}" +
            (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: "")
    }

    fun sourceFingerprint(owner: String, sourceKey: String): String {
        if (!ownerPattern.matches(owner)) reject("INVALID_SOURCE_OWNER")
        if (sourceKey.isBlank() || sourceKey.length > 16384) reject("INVALID_SOURCE_KEY")
        requireUnicode(sourceKey)
        if (sourceKey.any { it.isISOControl() } || sourceKey.toByteArray(Charsets.UTF_8).size > 16384) reject("INVALID_SOURCE_KEY")
        return sha256(owner + "\u0000" + sourceKey)
    }

    fun tag(raw: String): ContentTagName {
        val display = text(raw, 64, "TAG_TOO_LARGE").trim()
        if (display.isEmpty()) reject("EMPTY_TAG")
        val normalized = Normalizer.normalize(display, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .trim().replace(Regex("\\s+"), " ")
        text(normalized, 128, "TAG_TOO_LARGE")
        return ContentTagName(display, normalized)
    }

    fun validate(draft: ContentDraft): ValidatedContent {
        if (draft.bodyFormat !in setOf("plain", "markdown") ||
            (draft.bodyFormat == "markdown" && draft.kind != ContentKind.NOTE))
            reject("UNSUPPORTED_BODY_FORMAT")
        val title = text(draft.title, 300, "TITLE_TOO_LARGE").trim()
        if (title.isEmpty()) reject("EMPTY_TITLE")
        if (draft.body.length > MAX_BODY_BYTES) reject("BODY_TOO_LARGE")
        text(draft.body, MAX_BODY_BYTES, "BODY_TOO_LARGE", multiline = true)
        if (draft.body.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) reject("BODY_TOO_LARGE")
        val hasBody = draft.body.isNotBlank()
        when (draft.bodyState) {
            BodyState.LINK_ONLY, BodyState.UNAVAILABLE ->
                if (draft.body.isNotEmpty() || draft.coverage != BodyCoverage.NONE) reject("BODY_STATE_MISMATCH")
            else -> if (!hasBody || draft.coverage == BodyCoverage.NONE) reject("BODY_STATE_MISMATCH")
        }
        if (draft.kind == ContentKind.NOTE && draft.bodyState != BodyState.USER_AUTHORED) reject("KIND_STATE_MISMATCH")
        if (draft.kind == ContentKind.AI_SUMMARY && draft.bodyState != BodyState.GENERATED) reject("KIND_STATE_MISMATCH")
        if (draft.kind in setOf(ContentKind.WEB, ContentKind.RSS) &&
            draft.bodyState !in setOf(BodyState.LINK_ONLY, BodyState.EXTRACTED, BodyState.UNAVAILABLE)) reject("KIND_STATE_MISMATCH")
        if (draft.bodyState in setOf(BodyState.USER_AUTHORED, BodyState.GENERATED) && draft.coverage != BodyCoverage.FULL) reject("BODY_STATE_MISMATCH")
        val original = draft.originUrl?.trim()?.takeIf { it.isNotEmpty() }
        val canonical = original?.let(::canonicalUrl)
        if (draft.bodyState == BodyState.LINK_ONLY && canonical == null) reject("LINK_REQUIRED")
        if (draft.kind == ContentKind.WEB && canonical == null) reject("LINK_REQUIRED")
        val label = text(draft.sourceLabel, 256, "SOURCE_LABEL_TOO_LARGE").trim()
        if (draft.tags.size > MAX_TAGS) reject("TOO_MANY_TAGS")
        val tags = draft.tags.map(::tag).distinctBy { it.normalized }
        return ValidatedContent(draft.kind, title, draft.body, draft.bodyState, draft.coverage,
            original, canonical, label, Collections.unmodifiableList(tags), sha256(draft.body),
            draft.bodyFormat)
    }

    fun create(itemId: String, draft: ContentDraft, now: Long): ContentRecord {
        if (now < 0) reject("INVALID_TIME")
        return ContentRecord(uuid(itemId), 1L, now, now, validate(draft))
    }

    private fun checkEdit(current: ContentRecord, expectedRevision: Long, now: Long) {
        uuid(current.itemId)
        if (current.revision < 1 || current.createdAt < 0 || current.updatedAt < current.createdAt ||
            listOfNotNull(current.readAt, current.archivedAt, current.deletedAt).any { it < 0 }) reject("INVALID_RECORD")
        if (current.revision != expectedRevision) reject("REVISION_CONFLICT")
        if (current.deletedAt != null) reject("ITEM_DELETED")
        if (now < 0) reject("INVALID_TIME")
    }

    private fun nextRevision(current: ContentRecord): Long {
        if (current.revision == Long.MAX_VALUE) reject("REVISION_EXHAUSTED")
        return current.revision + 1
    }

    /** Caller must still enforce the revision in the eventual database transaction. */
    fun edit(current: ContentRecord, expectedRevision: Long, draft: ContentDraft, now: Long): ContentRecord {
        checkEdit(current, expectedRevision, now)
        val value = validate(draft)
        if (value == current.content) return current
        return current.copy(revision = nextRevision(current), updatedAt = maxOf(now, current.updatedAt), content = value)
    }

    fun setFlags(current: ContentRecord, expectedRevision: Long, now: Long,
                 read: Boolean? = null, favorite: Boolean? = null,
                 inboxPending: Boolean? = null): ContentRecord {
        checkEdit(current, expectedRevision, now)
        val clock = maxOf(now, current.updatedAt)
        val readAt = when (read) { true -> current.readAt ?: clock; false -> null; null -> current.readAt }
        val star = favorite ?: current.favorite
        val pending = inboxPending ?: current.inboxPending
        if (readAt == current.readAt && star == current.favorite && pending == current.inboxPending) return current
        return current.copy(revision = nextRevision(current), updatedAt = clock,
            readAt = readAt, favorite = star, inboxPending = pending)
    }
}
