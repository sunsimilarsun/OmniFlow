package dev.omniflow.omniflow.content

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Batch B / S02 v1 portable content format. It is NOT a Room entity or a SAF writer.
 * "article" is a file classification, not a new B05 ContentKind.
 *
 * Authority stays with the legacy B05 repository until S00+B10 explicitly activate
 * a verified file head. The codec must never make that decision itself.
 */
internal class S02Rejected(val code: String) : IllegalArgumentException(code)

internal enum class S02DocumentType(val wire: String) {
    ARTICLE("article"), EXCERPT("excerpt");
    companion object {
        fun fromWire(value: String): S02DocumentType =
            entries.firstOrNull { it.wire == value } ?: throw S02Rejected("S02_DOCUMENT_TYPE")
    }
}

internal enum class S02AnchorStatus { VALID, STALE, ORPHAN, PERMISSION_LOST }

internal data class S02SourceLink(
    val owner: String,
    val sourceKey: String,
    val sourceRevision: String?,
    val capturedAt: Long,
    val originalUrl: String?
)

internal data class S02Relation(val toItemId: String, val relationType: String)

internal data class S02Attachment(
    val logicalPath: String,
    val sha256: String,
    val byteLength: Long,
    val mediaType: String
)

/**
 * Anchors are over the SAVED B05 text, not live webpage DOM or a PDF.
 * sourceItemRevision is optional: legacy B10 v1 records only the body hash.
 */
internal data class S02ExcerptAnchor(
    val sourceItemId: String,
    val sourceBodyHash: String,
    val sourceItemRevision: Long?,
    val startUtf16: Int,
    val endUtf16: Int,
    val quote: String,
    val before: String,
    val after: String
) {
    val quoteHash: String get() = ContentContract.sha256(quote)

    fun status(current: ContentRecord?, permissionLost: Boolean = false): S02AnchorStatus {
        if (permissionLost) return S02AnchorStatus.PERMISSION_LOST
        if (current == null || current.deletedAt != null || current.itemId != sourceItemId)
            return S02AnchorStatus.ORPHAN
        if (current.content.bodyState == BodyState.LINK_ONLY ||
            current.content.bodyState == BodyState.UNAVAILABLE) return S02AnchorStatus.ORPHAN
        if (sourceItemRevision != null && sourceItemRevision != current.revision)
            return S02AnchorStatus.STALE
        val body = current.content.body
        if (current.content.bodyHash != sourceBodyHash ||
            startUtf16 < before.length || endUtf16 > body.length ||
            endUtf16 + after.length > body.length ||
            S02OpenContentCodec.splitsSurrogate(body, startUtf16) ||
            S02OpenContentCodec.splitsSurrogate(body, endUtf16)) return S02AnchorStatus.STALE
        if (body.substring(startUtf16, endUtf16) != quote ||
            body.substring(startUtf16 - before.length, startUtf16) != before ||
            body.substring(endUtf16, endUtf16 + after.length) != after) return S02AnchorStatus.STALE
        return S02AnchorStatus.VALID
    }
}

internal data class S02OpenRecord(
    val documentType: S02DocumentType,
    val itemId: String,
    val revision: Long,
    val kind: ContentKind,
    val title: String,
    val body: String,
    val bodyFormat: String,
    val bodyState: BodyState,
    val bodyCoverage: BodyCoverage,
    val bodyHash: String,
    val originUrl: String?,
    val sourceLabel: String,
    val createdAt: Long,
    val updatedAt: Long,
    val readAt: Long?,
    val favorite: Boolean,
    val inboxPending: Boolean,
    val archivedAt: Long?,
    val deletedAt: Long?,
    val tags: List<String>,
    val sources: List<S02SourceLink>,
    val relations: List<S02Relation>,
    val attachments: List<S02Attachment>,
    val anchor: S02ExcerptAnchor?
) {
    // A logical, device-independent path proposal; not a SAF documentId or a verified file.
    fun proposedPath(): String = when (documentType) {
        S02DocumentType.ARTICLE -> "Articles/" + itemId + ".json"
        S02DocumentType.EXCERPT -> "Excerpts/" + itemId + ".json"
    }
}

/** Rebuild-only projection. Never store it as an independent source of truth. */
internal data class S02SearchProjection(
    val itemId: String,
    val kind: String,
    val title: String,
    val bodyForFts: String,
    val tags: List<String>,
    val sourceLabel: String,
    val sourceOpenUrl: String?,
    val readAt: Long?,
    val favorite: Boolean,
    val inboxPending: Boolean,
    val bodyCoverage: String,
    val revision: Long
)

internal object S02OpenContentCodec {
    const val SCHEMA_VERSION = 1
    const val FORMAT = "omniflow.s02.content"
    private const val B10_PREFIX = "b10:excerpt:v1:"
    private val SHA = Regex("[0-9a-f]{64}")
    private val EDGE = Regex("[a-z][a-z0-9_]{0,31}")
    private val SAFE_ATTACHMENT = Regex("[A-Za-z0-9._/-]+")
    private val SENSITIVE_QUERY = Regex(
        "(?i)(?:^|[?&#;])(?:access[_-]?token|refresh[_-]?token|token|api[_-]?key|" +
            "auth(?:orization)?|session(?:id)?|secret|password|pass|signature|sig|" +
            "x-amz-[a-z0-9_-]+|x-goog-[a-z0-9_-]+|key|code)="
    )

    private fun reject(code: String): Nothing = throw S02Rejected(code)

    internal fun splitsSurrogate(text: String, index: Int): Boolean =
        index > 0 && index < text.length &&
            Character.isHighSurrogate(text[index - 1]) &&
            Character.isLowSurrogate(text[index])

    private fun validHash(hash: String) { if (!SHA.matches(hash)) reject("S02_INVALID_HASH") }
    private fun validUuid(id: String) {
        try { if (ContentContract.uuid(id) != id) reject("S02_INVALID_ID") }
        catch (_: ContentRejected) { reject("S02_INVALID_ID") }
    }

    /** A query key may be percent-encoded (including its '=' separator).
     * Reject sensitive keys before either URL or original source identity is
     * emitted. Unknown credential schemes still require B2 user review. */
    private fun sensitiveParameters(raw: String?): Boolean {
        if (raw == null) return false
        if (SENSITIVE_QUERY.containsMatchIn("?" + raw)) return true
        for (part in raw.split('&', ';')) {
            val rawName = part.substringBefore('=')
            if (rawName.isEmpty()) continue
            var decoded = rawName
            repeat(2) {
                decoded = try { URLDecoder.decode(decoded.replace("+", "%20"), "UTF-8") }
                catch (_: Exception) { reject("S02_INVALID_URL") }
                if (SENSITIVE_QUERY.containsMatchIn("?" + decoded + "=x"))
                    return true
            }
        }
        return false
    }

    /** No signed/token URL is silently copied into a user-visible file. */
    private fun safeUrl(value: String?) {
        if (value == null) return
        try { ContentContract.canonicalUrl(value) }
        catch (_: ContentRejected) { reject("S02_INVALID_URL") }
        val uri = try { URI(value) } catch (_: Exception) { reject("S02_INVALID_URL") }
        if (sensitiveParameters(uri.rawQuery) ||
            sensitiveParameters(uri.rawFragment) ||
            SENSITIVE_QUERY.containsMatchIn("#" + uri.rawFragment.orEmpty()))
            reject("S02_SENSITIVE_URL")
    }

    private fun sourceKeySafe(value: String) {
        // sourceKey is an identity, never replace it with a derived URL/hash.
        // If it embeds a query credential, refuse the file instead of redacting identity.
        if (SENSITIVE_QUERY.containsMatchIn(value)) reject("S02_SENSITIVE_SOURCE_KEY")
        if (value.startsWith("https://", true) || value.startsWith("http://", true))
            safeUrl(value)
    }

    /** Parse precisely the B10 v1 source_link identity already written by ExcerptAnchor. */
    fun anchorFromB10(source: S02SourceLink): S02ExcerptAnchor {
        if (source.owner != "b10_excerpt" || !source.sourceKey.startsWith(B10_PREFIX))
            reject("S02_B10_SOURCE")
        val token = source.sourceKey.removePrefix(B10_PREFIX)
        if (token.isEmpty() || source.sourceKey.length > 16000 ||
            !Regex("[A-Za-z0-9_-]+").matches(token)) reject("S02_B10_ENCODING")
        try {
            val bytes = Base64.getUrlDecoder().decode(token)
            if (Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != token)
                reject("S02_B10_ENCODING")
            val chars = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            S02StrictJson.check(chars)
            val value = JSONObject(chars)
            fields(value, setOf("unit", "itemId", "bodyHash", "start", "end", "quote", "before", "after"))
            if (str(value, "unit") != "utf16") reject("S02_B10_UNIT")
            val anchor = S02ExcerptAnchor(
                str(value, "itemId"), str(value, "bodyHash"), null,
                integer(value, "start"), integer(value, "end"),
                str(value, "quote"), str(value, "before"), str(value, "after")
            )
            validateAnchor(anchor)
            if (source.sourceRevision != anchor.sourceBodyHash) reject("S02_B10_REVISION")
            return anchor
        } catch (e: S02Rejected) { throw e }
        catch (_: Exception) { reject("S02_B10_ENCODING") }
    }

    /**
     * Adapter for the true B05 record plus its source_link and outgoing edges.
     * Callers must supply a transactionally consistent snapshot; list/get is NOT one.
     */
    fun fromB05(
        record: ContentRecord,
        sources: List<S02SourceLink>,
        relations: List<S02Relation>,
        attachments: List<S02Attachment> = emptyList()
    ): S02OpenRecord {
        val excerptSources = sources.filter { it.owner == "b10_excerpt" }
        val type = if (excerptSources.isNotEmpty()) S02DocumentType.EXCERPT
                   else S02DocumentType.ARTICLE
        val anchor = if (type == S02DocumentType.EXCERPT) {
            if (excerptSources.size != 1) reject("S02_AMBIGUOUS_EXCERPT")
            anchorFromB10(excerptSources.single())
        } else null
        val c = record.content
        return validate(S02OpenRecord(
            type, record.itemId, record.revision, c.kind, c.title, c.body, c.bodyFormat,
            c.bodyState, c.coverage, c.bodyHash, c.originUrl, c.sourceLabel,
            record.createdAt, record.updatedAt, record.readAt, record.favorite,
            record.inboxPending, record.archivedAt, record.deletedAt,
            c.tags.map { it.display }, sources, relations, attachments, anchor
        ))
    }

    private fun validateAnchor(a: S02ExcerptAnchor) {
        validUuid(a.sourceItemId)
        validHash(a.sourceBodyHash)
        if (a.sourceItemRevision != null && a.sourceItemRevision < 1L)
            reject("S02_ANCHOR_REVISION")
        if (a.startUtf16 < 0 || a.endUtf16 <= a.startUtf16 ||
            a.endUtf16 - a.startUtf16 > 2048 ||
            a.endUtf16 - a.startUtf16 != a.quote.length ||
            a.before.length > 49 || a.after.length > 73 ||
            a.before.length > a.startUtf16 ||
            splitsSurrogate(a.quote, 0) || splitsSurrogate(a.quote, a.quote.length))
            reject("S02_ANCHOR_RANGE")
        for (part in listOf(a.quote, a.before, a.after)) {
            try { ContentContract.requireUnicode(part) }
            catch (_: ContentRejected) { reject("S02_ANCHOR_UNICODE") }
        }
    }

    fun validate(v: S02OpenRecord): S02OpenRecord {
        validUuid(v.itemId)
        if (v.revision < 1L || v.createdAt < 0 || v.updatedAt < v.createdAt ||
            listOfNotNull(v.readAt, v.archivedAt, v.deletedAt).any { it < 0 })
            reject("S02_INVALID_REVISION_TIME")
        val draft = ContentDraft(v.kind, v.title, v.body, v.bodyState, v.bodyCoverage,
            v.originUrl, v.sourceLabel, v.tags, v.bodyFormat)
        val content = try { ContentContract.validate(draft) }
                      catch (e: ContentRejected) { reject("S02_B05_" + e.code) }
        if (content.title != v.title || content.sourceLabel != v.sourceLabel ||
            content.tags.map { it.display } != v.tags)
            reject("S02_NON_CANONICAL_CONTENT")
        if (content.bodyHash != v.bodyHash) reject("S02_BODY_HASH_MISMATCH")
        safeUrl(v.originUrl)
        when (v.documentType) {
            S02DocumentType.ARTICLE -> {
                if (v.kind !in setOf(ContentKind.WEB, ContentKind.RSS, ContentKind.AI_SUMMARY) ||
                    v.anchor != null || v.sources.any { it.owner == "b10_excerpt" })
                    reject("S02_KIND_TYPE_MISMATCH")
            }
            S02DocumentType.EXCERPT -> {
                if (v.kind != ContentKind.NOTE || v.anchor == null ||
                    v.sources.count { it.owner == "b10_excerpt" } != 1)
                    reject("S02_KIND_TYPE_MISMATCH")
                validateAnchor(v.anchor)
                val origin = anchorFromB10(v.sources.single { it.owner == "b10_excerpt" })
                if (v.anchor.copy(sourceItemRevision = null) != origin)
                    reject("S02_ANCHOR_SOURCE_MISMATCH")
                // A deleted source can have its B05 relation removed. Do not invent it.
                if (v.relations.any { it.relationType == "excerpt_of" &&
                        it.toItemId != v.anchor.sourceItemId })
                    reject("S02_ANCHOR_RELATION_MISMATCH")
            }
        }
        if (v.sources.size > 64 || v.relations.size > 64 || v.attachments.size > 128)
            reject("S02_TOO_MANY_LINKS")
        val tuples = mutableSetOf<Pair<String, String>>()
        for (s in v.sources) {
            try { ContentContract.sourceFingerprint(s.owner, s.sourceKey) }
            catch (_: ContentRejected) { reject("S02_INVALID_SOURCE") }
            if (!tuples.add(s.owner to s.sourceKey)) reject("S02_DUPLICATE_SOURCE")
            if (s.capturedAt < 0 || (s.sourceRevision != null &&
                    (s.sourceRevision.length > 256 ||
                    s.sourceRevision.any { it.isISOControl() })))
                reject("S02_INVALID_SOURCE")
            try { s.sourceRevision?.let { ContentContract.requireUnicode(it) } }
            catch (_: ContentRejected) { reject("S02_INVALID_SOURCE") }
            sourceKeySafe(s.sourceKey)
            safeUrl(s.originalUrl)
        }
        val edges = mutableSetOf<Pair<String, String>>()
        for (edge in v.relations) {
            validUuid(edge.toItemId)
            if (!EDGE.matches(edge.relationType) ||
                !edges.add(edge.toItemId to edge.relationType))
                reject("S02_INVALID_RELATION")
        }
        val paths = mutableSetOf<String>()
        for (a in v.attachments) {
            validHash(a.sha256)
            val segments = a.logicalPath.split('/')
            if (!a.logicalPath.startsWith("Attachments/") || a.byteLength < 0 ||
                !SAFE_ATTACHMENT.matches(a.logicalPath) ||
                segments.any { it.isEmpty() || it == "." || it == ".." } ||
                !paths.add(a.logicalPath.lowercase(java.util.Locale.ROOT)) ||
                a.mediaType.length !in 3..128 ||
                a.mediaType.any { it.isISOControl() })
                reject("S02_INVALID_ATTACHMENT")
        }
        return v
    }

    fun projection(v: S02OpenRecord): S02SearchProjection? {
        validate(v)
        if (v.deletedAt != null || v.archivedAt != null) return null
        return S02SearchProjection(v.itemId, v.kind.name.lowercase(), v.title, v.body,
            v.tags, v.sourceLabel, v.originUrl, v.readAt, v.favorite, v.inboxPending,
            v.bodyCoverage.name.lowercase(), v.revision)
    }

    /** Explicitly selected scope only; no automatic whole-article AI context. */
    fun selectedForAi(v: S02OpenRecord, startUtf16: Int, endUtf16: Int,
                      userConfirmed: Boolean): String {
        validate(v)
        if (!userConfirmed) reject("S02_AI_SCOPE_NOT_CONFIRMED")
        if (v.deletedAt != null || v.bodyState == BodyState.LINK_ONLY ||
            v.bodyState == BodyState.UNAVAILABLE || startUtf16 < 0 ||
            endUtf16 <= startUtf16 || endUtf16 > v.body.length ||
            splitsSurrogate(v.body, startUtf16) || splitsSurrogate(v.body, endUtf16))
            reject("S02_AI_INVALID_SELECTION")
        return v.body.substring(startUtf16, endUtf16)
    }

    private fun nullable(value: Any?): Any = value ?: JSONObject.NULL
    private fun JSONObject.putNull(name: String, value: Any?) { put(name, nullable(value)) }
    private fun sourceJson(s: S02SourceLink) = JSONObject().apply {
        put("owner", s.owner); put("sourceKey", s.sourceKey)
        putNull("sourceRevision", s.sourceRevision); put("capturedAt", s.capturedAt)
        putNull("originalUrl", s.originalUrl)
    }
    private fun anchorJson(a: S02ExcerptAnchor) = JSONObject().apply {
        put("sourceItemId", a.sourceItemId); put("sourceBodyHash", a.sourceBodyHash)
        putNull("sourceItemRevision", a.sourceItemRevision); put("startUtf16", a.startUtf16)
        put("endUtf16", a.endUtf16); put("quote", a.quote); put("quoteHash", a.quoteHash)
        put("before", a.before); put("after", a.after); put("unit", "utf16")
    }

    fun encode(record: S02OpenRecord): String {
        val v = validate(record)
        val json = JSONObject().apply {
            put("format", FORMAT); put("schemaVersion", SCHEMA_VERSION)
            put("documentType", v.documentType.wire); put("itemId", v.itemId)
            put("revision", v.revision); put("kind", v.kind.name.lowercase())
            put("title", v.title); put("body", v.body); put("bodyFormat", v.bodyFormat)
            put("bodyState", v.bodyState.name.lowercase())
            put("bodyCoverage", v.bodyCoverage.name.lowercase()); put("bodyHash", v.bodyHash)
            putNull("originUrl", v.originUrl); put("sourceLabel", v.sourceLabel)
            put("createdAt", v.createdAt); put("updatedAt", v.updatedAt)
            putNull("readAt", v.readAt); put("favorite", v.favorite)
            put("inboxPending", v.inboxPending); putNull("archivedAt", v.archivedAt)
            putNull("deletedAt", v.deletedAt); put("tags", JSONArray(v.tags))
            put("sources", JSONArray().apply { v.sources.forEach { put(sourceJson(it)) } })
            put("relations", JSONArray().apply { v.relations.forEach {
                put(JSONObject().put("toItemId", it.toItemId).put("relationType", it.relationType))
            } })
            put("attachments", JSONArray().apply { v.attachments.forEach {
                put(JSONObject().put("logicalPath", it.logicalPath)
                    .put("sha256", it.sha256).put("byteLength", it.byteLength)
                    .put("mediaType", it.mediaType))
            } })
            putNull("anchor", v.anchor?.let(::anchorJson))
        }.toString()
        if (json.toByteArray(Charsets.UTF_8).size > ContentContract.MAX_BODY_BYTES * 2L)
            reject("S02_FILE_TOO_LARGE")
        return json
    }

    private fun fields(o: JSONObject, expected: Set<String>) {
        val actual = mutableSetOf<String>()
        val keys = o.keys()
        while (keys.hasNext()) actual.add(keys.next())
        if (actual != expected) reject("S02_UNKNOWN_OR_MISSING_FIELDS")
    }
    private fun str(o: JSONObject, key: String): String =
        o.get(key) as? String ?: reject("S02_FIELD_TYPE")
    private fun optionalStr(o: JSONObject, key: String): String? =
        when (val x = o.get(key)) {
            JSONObject.NULL -> null
            is String -> x
            else -> reject("S02_FIELD_TYPE")
        }
    private fun long(o: JSONObject, key: String): Long =
        when (val x = o.get(key)) {
            is Int -> x.toLong()
            is Long -> x
            else -> reject("S02_FIELD_TYPE")
        }
    private fun optionalLong(o: JSONObject, key: String): Long? =
        if (o.isNull(key)) null else long(o, key)
    private fun integer(o: JSONObject, key: String): Int {
        val n = long(o, key)
        if (n < Int.MIN_VALUE.toLong() || n > Int.MAX_VALUE.toLong()) reject("S02_FIELD_TYPE")
        return n.toInt()
    }
    private fun bool(o: JSONObject, key: String): Boolean =
        o.get(key) as? Boolean ?: reject("S02_FIELD_TYPE")
    private fun objects(o: JSONObject, key: String, maximum: Int): List<JSONObject> {
        val a = o.get(key) as? JSONArray ?: reject("S02_FIELD_TYPE")
        if (a.length() > maximum) reject("S02_TOO_MANY_LINKS")
        return (0 until a.length()).map {
            a.get(it) as? JSONObject ?: reject("S02_FIELD_TYPE")
        }
    }
    private fun <T : Enum<T>> enumValue(values: Array<T>, raw: String): T =
        values.firstOrNull { it.name.lowercase() == raw } ?: reject("S02_ENUM")

    fun decode(raw: String): S02OpenRecord {
        if (raw.toByteArray(Charsets.UTF_8).size > ContentContract.MAX_BODY_BYTES * 2L)
            reject("S02_FILE_TOO_LARGE")
        try {
            S02StrictJson.check(raw)
            val o = JSONObject(raw)
            fields(o, setOf("format", "schemaVersion", "documentType", "itemId",
                "revision", "kind", "title", "body", "bodyFormat", "bodyState",
                "bodyCoverage", "bodyHash", "originUrl", "sourceLabel",
                "createdAt", "updatedAt", "readAt", "favorite", "inboxPending",
                "archivedAt", "deletedAt", "tags", "sources", "relations",
                "attachments", "anchor"))
            if (str(o, "format") != FORMAT || integer(o, "schemaVersion") != SCHEMA_VERSION)
                reject("S02_UNSUPPORTED_SCHEMA")
            val tagsArray = o.get("tags") as? JSONArray ?: reject("S02_FIELD_TYPE")
            if (tagsArray.length() > ContentContract.MAX_TAGS) reject("S02_TOO_MANY_TAGS")
            val tags = (0 until tagsArray.length()).map {
                tagsArray.get(it) as? String ?: reject("S02_FIELD_TYPE")
            }
            val sources = objects(o, "sources", 64).map { s ->
                fields(s, setOf("owner", "sourceKey", "sourceRevision", "capturedAt", "originalUrl"))
                S02SourceLink(str(s, "owner"), str(s, "sourceKey"),
                    optionalStr(s, "sourceRevision"), long(s, "capturedAt"),
                    optionalStr(s, "originalUrl"))
            }
            val relations = objects(o, "relations", 64).map { e ->
                fields(e, setOf("toItemId", "relationType"))
                S02Relation(str(e, "toItemId"), str(e, "relationType"))
            }
            val attachments = objects(o, "attachments", 128).map { a ->
                fields(a, setOf("logicalPath", "sha256", "byteLength", "mediaType"))
                S02Attachment(str(a, "logicalPath"), str(a, "sha256"),
                    long(a, "byteLength"), str(a, "mediaType"))
            }
            val anchorValue = o.get("anchor")
            val anchor = if (anchorValue == JSONObject.NULL) null else {
                val a = anchorValue as? JSONObject ?: reject("S02_FIELD_TYPE")
                fields(a, setOf("sourceItemId", "sourceBodyHash", "sourceItemRevision",
                    "startUtf16", "endUtf16", "quote", "quoteHash", "before", "after", "unit"))
                if (str(a, "unit") != "utf16") reject("S02_ANCHOR_UNIT")
                val parsed = S02ExcerptAnchor(str(a, "sourceItemId"),
                    str(a, "sourceBodyHash"), optionalLong(a, "sourceItemRevision"),
                    integer(a, "startUtf16"), integer(a, "endUtf16"),
                    str(a, "quote"), str(a, "before"), str(a, "after"))
                if (str(a, "quoteHash") != parsed.quoteHash) reject("S02_QUOTE_HASH_MISMATCH")
                parsed
            }
            return validate(S02OpenRecord(
                S02DocumentType.fromWire(str(o, "documentType")),
                str(o, "itemId"), long(o, "revision"),
                enumValue(ContentKind.entries.toTypedArray(), str(o, "kind")),
                str(o, "title"), str(o, "body"), str(o, "bodyFormat"),
                enumValue(BodyState.entries.toTypedArray(), str(o, "bodyState")),
                enumValue(BodyCoverage.entries.toTypedArray(), str(o, "bodyCoverage")),
                str(o, "bodyHash"), optionalStr(o, "originUrl"), str(o, "sourceLabel"),
                long(o, "createdAt"), long(o, "updatedAt"), optionalLong(o, "readAt"),
                bool(o, "favorite"), bool(o, "inboxPending"),
                optionalLong(o, "archivedAt"), optionalLong(o, "deletedAt"),
                tags, sources, relations, attachments, anchor
            ))
        } catch (e: S02Rejected) { throw e }
        catch (e: ContentRejected) { reject("S02_B05_" + e.code) }
        catch (_: Exception) { reject("S02_MALFORMED_JSON") }
    }
}
