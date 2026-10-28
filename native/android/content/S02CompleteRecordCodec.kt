package dev.omniflow.omniflow.content

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/** Exact B05 tag identity. Neither tagId nor position can be reconstructed
 * from the v1 display-name-only content view or by re-normalizing during import. */
internal data class S02TagBinding(
    val tagId: String,
    val displayName: String,
    val normalizedName: String,
    val position: Int
)

/** An incoming relation may originate in S01 NOTE / other B05 content. */
internal data class S02IncomingRelation(
    val fromItemId: String,
    val relationType: String
)

/**
 * v2 envelope for a FULL snapshot, constructed ONLY after B05 has supplied
 * actual tag rows and incoming relations from its consistent Room snapshot.
 * B1 does not implement its own Room query or a second writer.
 */
internal data class S02CompleteRecord(
    val content: S02OpenRecord,
    val tagBindings: List<S02TagBinding>,
    val incomingRelations: List<S02IncomingRelation>,
    val sourceFingerprint: String
)

/** Rehydration view for B10 integration; strictly no database writes. */
internal data class S02B05Readback(
    val record: ContentRecord,
    val sources: List<S02SourceLink>,
    val tags: List<S02TagBinding>,
    val outgoingRelations: List<S02Relation>,
    val incomingRelations: List<S02IncomingRelation>,
    val attachments: List<S02Attachment>
)

internal sealed class S02DecodedFile {
    /** Old v1 file can be read, but lacks tag IDs and incoming-graph closure.
     * NEVER claim this is a complete, authority-eligible migration candidate. */
    data class LegacyV1(val content: S02OpenRecord) : S02DecodedFile()
    data class CompleteV2(val value: S02CompleteRecord) : S02DecodedFile()
}

/**
 * Schema v2 delegates EVERY base field to the existing v1 codec.
 * v1 remains decodable for backwards compatibility; only v2 can be
 * eligible for the S00 verified-file staging gate (still not activation).
 */
internal object S02CompleteRecordCodec {
    const val FORMAT = S02OpenContentCodec.FORMAT
    const val SCHEMA_VERSION = 2
    private val SHA = Regex("[0-9a-f]{64}")
    private val EDGE = Regex("[a-z][a-z0-9_]{0,31}")

    private fun fail(code: String): Nothing = throw S02Rejected(code)
    private fun JSONObject.fields(expected: Set<String>) {
        if (length() != expected.size || !expected.all { has(it) })
            fail("S02_V2_INVALID_FIELDS")
    }
    private fun JSONObject.strictString(name: String): String =
        get(name) as? String ?: fail("S02_V2_FIELD_TYPE")
    private fun JSONObject.strictInt(name: String): Int {
        val x = get(name)
        return when (x) {
            is Int -> x
            is Long -> if (x >= Int.MIN_VALUE.toLong() && x <= Int.MAX_VALUE.toLong()) x.toInt()
                       else fail("S02_V2_FIELD_TYPE")
            else -> fail("S02_V2_FIELD_TYPE")
        }
    }
    private fun JSONObject.array(name: String, max: Int): List<JSONObject> {
        val raw = get(name) as? JSONArray ?: fail("S02_V2_FIELD_TYPE")
        if (raw.length() > max) fail("S02_V2_TOO_MANY")
        return (0 until raw.length()).map { i ->
            raw.get(i) as? JSONObject ?: fail("S02_V2_FIELD_TYPE")
        }
    }

    fun validate(value: S02CompleteRecord): S02CompleteRecord {
        val c = S02OpenContentCodec.validate(value.content)
        if (value.tagBindings.size != c.tags.size ||
            value.tagBindings.size > ContentContract.MAX_TAGS)
            fail("S02_TAG_BINDING_COUNT")
        val ids = HashSet<String>()
        value.tagBindings.forEachIndexed { i, t ->
            if (t.position != i || t.displayName != c.tags[i] ||
                t.position < 0 || !ids.add(t.tagId)) fail("S02_TAG_BINDING_ORDER")
            try {
                if (ContentContract.uuid(t.tagId) != t.tagId ||
                    ContentContract.tag(t.displayName).normalized != t.normalizedName)
                    fail("S02_TAG_BINDING_IDENTITY")
            } catch (_: ContentRejected) { fail("S02_TAG_BINDING_IDENTITY") }
        }
        if (value.incomingRelations.size > 128) fail("S02_TOO_MANY_INCOMING")
        val refs = HashSet<Pair<String, String>>()
        value.incomingRelations.forEach { edge ->
            try { if (ContentContract.uuid(edge.fromItemId) != edge.fromItemId)
                fail("S02_INVALID_INCOMING")
            } catch (_: ContentRejected) { fail("S02_INVALID_INCOMING") }
            if (!EDGE.matches(edge.relationType) ||
                !refs.add(edge.fromItemId to edge.relationType))
                fail("S02_INVALID_INCOMING")
        }
        // A self-edge must exist in both incident directions if present.
        for (outgoing in c.relations.filter { it.toItemId == c.itemId }) {
            if (value.incomingRelations.none {
                it.fromItemId == c.itemId && it.relationType == outgoing.relationType
            }) fail("S02_SELF_RELATION_MISMATCH")
        }
        for (incoming in value.incomingRelations.filter { it.fromItemId == c.itemId }) {
            if (c.relations.none {
                it.toItemId == c.itemId && it.relationType == incoming.relationType
            }) fail("S02_SELF_RELATION_MISMATCH")
        }
        if (!SHA.matches(value.sourceFingerprint) ||
            value.sourceFingerprint != sourceHash(c, value.tagBindings, value.incomingRelations))
            fail("S02_SOURCE_FINGERPRINT_MISMATCH")
        return value
    }

    private fun bindingJson(t: S02TagBinding) = JSONObject()
        .put("tagId", t.tagId)
        .put("displayName", t.displayName)
        .put("normalizedName", t.normalizedName)
        .put("position", t.position)

    private fun relationJson(edge: S02IncomingRelation) = JSONObject()
        .put("fromItemId", edge.fromItemId)
        .put("relationType", edge.relationType)

    /**
     * PRE-FREEZE v2 source fingerprint (domain wire order v1). It uses explicit
     * nullable flags + big-endian 8-byte UTF-8 lengths, NOT org.json.toString()
     * object key order. The latter is not stable across JSON implementations.
     *
     * S01's audit uses the same length-prefixed pattern. Identity, flags,
     * full body, owner/key/revision, both incident edges, tag IDs/positions,
     * attachment manifest and the exact UTF-16 excerpt anchor all contribute.
     * Unordered graph/source lists are sorted without changing stored order.
     */
    fun sourceHash(
        content: S02OpenRecord,
        tags: List<S02TagBinding>,
        incoming: List<S02IncomingRelation>
    ): String {
        S02OpenContentCodec.validate(content)
        val digest = MessageDigest.getInstance("SHA-256")
        fun put(value: String?) {
            if (value == null) { digest.update(0.toByte()); return }
            ContentContract.requireUnicode(value)
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(1.toByte())
            digest.update(ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array())
            digest.update(bytes)
        }
        fun number(value: Number?) = put(value?.toString())
        put("omniflow.s02.source.v2.domain-length-prefix.v1")
        put(content.documentType.wire)
        put(content.itemId)
        number(content.revision)
        put(content.kind.name.lowercase(Locale.ROOT))
        put(content.title)
        put(content.body)
        put(content.bodyFormat)
        put(content.bodyState.name.lowercase(Locale.ROOT))
        put(content.bodyCoverage.name.lowercase(Locale.ROOT))
        put(content.bodyHash)
        put(content.originUrl)
        put(content.sourceLabel)
        number(content.createdAt)
        number(content.updatedAt)
        number(content.readAt)
        put(content.favorite.toString())
        put(content.inboxPending.toString())
        number(content.archivedAt)
        number(content.deletedAt)
        number(content.tags.size)
        content.tags.forEach(::put)
        number(tags.size)
        for (t in tags) {
            put(t.tagId); put(t.displayName); put(t.normalizedName)
            number(t.position)
        }
        val sources = content.sources.sortedWith(
            compareBy<S02SourceLink> { it.owner }.thenBy { it.sourceKey })
        number(sources.size)
        for (s in sources) {
            put(s.owner); put(s.sourceKey); put(s.sourceRevision)
            number(s.capturedAt); put(s.originalUrl)
        }
        val outgoing = content.relations.sortedWith(
            compareBy<S02Relation> { it.toItemId }.thenBy { it.relationType })
        number(outgoing.size)
        for (edge in outgoing) {
            put(edge.toItemId); put(edge.relationType)
        }
        val incomingSorted = incoming.sortedWith(
            compareBy<S02IncomingRelation> { it.fromItemId }.thenBy { it.relationType })
        number(incomingSorted.size)
        for (edge in incomingSorted) {
            put(edge.fromItemId); put(edge.relationType)
        }
        val files = content.attachments.sortedBy { it.logicalPath }
        number(files.size)
        for (file in files) {
            put(file.logicalPath); put(file.sha256)
            number(file.byteLength); put(file.mediaType)
        }
        val anchor = content.anchor
        put(if (anchor == null) "absent" else "present")
        if (anchor != null) {
            put(anchor.sourceItemId); put(anchor.sourceBodyHash)
            number(anchor.sourceItemRevision)
            number(anchor.startUtf16); number(anchor.endUtf16)
            put(anchor.quote); put(anchor.before); put(anchor.after)
        }
        return digest.digest().joinToString("") {
            "%02x".format(Locale.ROOT, it.toInt() and 255)
        }
    }

    fun seal(
        content: S02OpenRecord,
        tags: List<S02TagBinding>,
        incoming: List<S02IncomingRelation>
    ): S02CompleteRecord {
        val value = S02CompleteRecord(content, tags.toList(), incoming.toList(),
            sourceHash(content, tags, incoming))
        return validate(value)
    }

    fun encode(value: S02CompleteRecord): String {
        val record = validate(value)
        val output = JSONObject()
            .put("format", FORMAT)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("record", JSONObject(S02OpenContentCodec.encode(record.content)))
            .put("tagBindings", JSONArray().apply {
                record.tagBindings.forEach { put(bindingJson(it)) }
            })
            .put("incomingRelations", JSONArray().apply {
                record.incomingRelations.forEach { put(relationJson(it)) }
            })
            .put("sourceFingerprint", record.sourceFingerprint)
            .toString()
        if (output.toByteArray(Charsets.UTF_8).size > ContentContract.MAX_BODY_BYTES * 2L)
            fail("S02_FILE_TOO_LARGE")
        return output
    }

    private fun decodeV2(obj: JSONObject): S02CompleteRecord {
        obj.fields(setOf("format", "schemaVersion", "record", "tagBindings",
            "incomingRelations", "sourceFingerprint"))
        if (obj.strictString("format") != FORMAT ||
            obj.strictInt("schemaVersion") != SCHEMA_VERSION)
            fail("S02_UNSUPPORTED_SCHEMA")
        val base = obj.get("record") as? JSONObject ?: fail("S02_V2_FIELD_TYPE")
        val content = S02OpenContentCodec.decode(base.toString())
        val tags = obj.array("tagBindings", ContentContract.MAX_TAGS).map { t ->
            t.fields(setOf("tagId", "displayName", "normalizedName", "position"))
            S02TagBinding(t.strictString("tagId"), t.strictString("displayName"),
                t.strictString("normalizedName"), t.strictInt("position"))
        }
        val incoming = obj.array("incomingRelations", 128).map { edge ->
            edge.fields(setOf("fromItemId", "relationType"))
            S02IncomingRelation(edge.strictString("fromItemId"),
                edge.strictString("relationType"))
        }
        return validate(S02CompleteRecord(content, tags, incoming,
            obj.strictString("sourceFingerprint")))
    }

    fun decodeAny(raw: String): S02DecodedFile {
        if (raw.toByteArray(Charsets.UTF_8).size > ContentContract.MAX_BODY_BYTES * 2L)
            fail("S02_FILE_TOO_LARGE")
        try {
            S02StrictJson.check(raw)
            val value = JSONObject(raw)
            if (value.opt("format") != FORMAT) fail("S02_UNSUPPORTED_SCHEMA")
            return when (value.opt("schemaVersion")) {
                1 -> S02DecodedFile.LegacyV1(S02OpenContentCodec.decode(raw))
                2 -> S02DecodedFile.CompleteV2(decodeV2(value))
                else -> fail("S02_UNSUPPORTED_SCHEMA")
            }
        } catch (e: S02Rejected) { throw e }
        catch (e: ContentRejected) { fail("S02_INVALID_UNICODE") }
        catch (_: Exception) { fail("S02_MALFORMED_JSON") }
    }

    fun decodeComplete(raw: String): S02CompleteRecord =
        when (val version = decodeAny(raw)) {
            is S02DecodedFile.CompleteV2 -> version.value
            is S02DecodedFile.LegacyV1 -> fail("S02_V1_INCOMPLETE_SOURCE")
        }

    fun readBack(value: S02CompleteRecord): S02B05Readback {
        val v = validate(value)
        val c = v.content
        val validated = try {
            ContentContract.validate(ContentDraft(
                c.kind, c.title, c.body, c.bodyState, c.bodyCoverage,
                c.originUrl, c.sourceLabel, c.tags, c.bodyFormat))
        } catch (e: ContentRejected) { fail("S02_B05_" + e.code) }
        return S02B05Readback(ContentRecord(
            c.itemId, c.revision, c.createdAt, c.updatedAt, validated,
            c.readAt, c.favorite, c.inboxPending, c.archivedAt, c.deletedAt
        ), c.sources.toList(), v.tagBindings.toList(), c.relations.toList(),
            v.incomingRelations.toList(), c.attachments.toList())
    }
}
