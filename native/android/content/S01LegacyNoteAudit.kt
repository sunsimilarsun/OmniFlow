package dev.omniflow.omniflow.content

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/** B1 only: a complete, read-only Room snapshot is the input. This is not a cutover receipt. */
internal object S01LegacyNoteAudit {
    const val FORMAT = "omniflow.s01-legacy-note-audit.v1"
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val hash = Regex("[0-9a-f]{64}")
    private val relationType = Regex("[a-z][a-z0-9_]{0,31}")

    data class Tag(val id: String, val name: String, val normalized: String, val position: Int)
    data class Source(val owner: String, val key: String, val capturedAt: Long,
                      val revision: String?, val originalUrl: String?)
    data class Edge(val from: String, val to: String, val type: String,
                    val fromKind: String, val toKind: String,
                    val fromDeletedAt: Long?, val toDeletedAt: Long?)
    data class Note(
        val id: String, val revision: Long, val title: String, val body: String,
        val bodyFormat: String, val bodyState: String, val bodyCoverage: String,
        val originUrl: String?, val sourceLabel: String, val storedBodyHash: String,
        val createdAt: Long, val updatedAt: Long, val readAt: Long?,
        val favorite: Boolean, val inboxPending: Boolean,
        val archivedAt: Long?, val deletedAt: Long?,
        val tags: List<Tag>, val sources: List<Source>,
        val incoming: List<Edge>, val outgoing: List<Edge>
    )
    data class Snapshot(val schemaVersion: Int, val capturedAt: Long,
                        val notes: List<Note>, val distinctIncidentRelationCount: Int)
    data class Entry(val id: String, val revision: Long, val storedBodyHash: String,
                     val computedBodyHash: String?, val sourceHash: String?,
                     val state: String, val errorCode: String?,
                     val sourceLinkCount: Int, val tagCount: Int,
                     val incomingCount: Int, val outgoingCount: Int,
                     val fileReferenceCount: Int)
    data class Report(val format: String, val capturedAt: Long, val schemaVersion: Int,
                      val sourceCount: Int, val eligibleCount: Int, val stagedCount: Int,
                      val verifiedCount: Int, val activatedCount: Int, val skippedCount: Int,
                      val conflictCount: Int, val tombstoneCount: Int, val relationCount: Int,
                      val entries: List<Entry>)

    /** Unambiguous, order-invariant UTF-8 digest over the complete *current* business state.
     * Unlike Room revision/bodyHash, this changes when an incoming edge changes. */
    fun sourceFingerprint(note: Note): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun put(value: String?) {
            if (value == null) { digest.update(0.toByte()); return }
            ContentContract.requireUnicode(value)
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(1.toByte())
            digest.update(ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array())
            digest.update(bytes)
        }
        put(FORMAT)
        listOf(note.id, note.revision.toString(), note.title, note.body,
            note.bodyFormat, note.bodyState, note.bodyCoverage, note.originUrl,
            note.sourceLabel, note.storedBodyHash, note.createdAt.toString(),
            note.updatedAt.toString(), note.readAt?.toString(), note.favorite.toString(),
            note.inboxPending.toString(), note.archivedAt?.toString(),
            note.deletedAt?.toString()).forEach(::put)
        note.tags.sortedWith(compareBy<Tag> { it.position }.thenBy { it.id }).also { tags ->
            put(tags.size.toString())
            tags.forEach { put(it.id); put(it.name); put(it.normalized); put(it.position.toString()) }
        }
        note.sources.sortedWith(compareBy<Source> { it.owner }.thenBy { it.key }).also { sources ->
            put(sources.size.toString())
            sources.forEach {
                put(it.owner); put(it.key); put(it.capturedAt.toString())
                put(it.revision); put(it.originalUrl)
            }
        }
        fun edges(edges: List<Edge>) {
            val sorted = edges.sortedWith(compareBy<Edge> { it.from }.thenBy { it.to }.thenBy { it.type })
            put(sorted.size.toString())
            sorted.forEach {
                put(it.from); put(it.to); put(it.type); put(it.fromKind); put(it.toKind)
                put(it.fromDeletedAt?.toString()); put(it.toDeletedAt?.toString())
            }
        }
        edges(note.incoming)
        edges(note.outgoing)
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }

    /** No record is ever reported staged, verified or file_primary by this source-only audit. */
    fun inspect(note: Note): Entry {
        var computed: String? = null
        var sourceHash: String? = null
        var error: String? = null
        fun reject(code: String) { if (error == null) error = code }
        if (!uuid.matches(note.id) || note.revision < 1) reject("INVALID_ID_OR_REVISION")
        if (note.bodyFormat !in setOf("plain", "markdown") ||
            note.bodyState != "user_authored" || note.bodyCoverage != "full" ||
            note.body.isBlank()) reject("INVALID_NOTE_FORMAT")
        if (note.createdAt < 0 || note.updatedAt < note.createdAt ||
            listOfNotNull(note.readAt, note.archivedAt, note.deletedAt).any { it < 0 }) {
            reject("INVALID_NOTE_TIME")
        }
        computed = try { ContentContract.sha256(note.body) }
            catch (_: IllegalArgumentException) { reject("INVALID_UNICODE"); null }
        if (!hash.matches(note.storedBodyHash) ||
            (computed != null && computed != note.storedBodyHash)) reject("BODY_HASH_MISMATCH")
        if (note.tags.size > ContentContract.MAX_TAGS ||
            note.tags.any { it.position < 0 || it.id.isEmpty() || it.name.isEmpty() } ||
            note.tags.map { it.position }.toSet().size != note.tags.size ||
            note.tags.map { it.id }.toSet().size != note.tags.size ||
            note.tags.map { it.normalized }.toSet().size != note.tags.size) reject("TAG_INTEGRITY")
        if (note.sources.size > 128 || note.incoming.size > 128 || note.outgoing.size > 128) {
            reject("LEGACY_NOTE_V2_LIMIT")
        }
        if (note.sources.map { it.owner to it.key }.toSet().size != note.sources.size ||
            note.sources.any {
                it.capturedAt < 0 || runCatching {
                    ContentContract.sourceFingerprint(it.owner, it.key)
                }.isFailure
            }) reject("SOURCE_LINK_INTEGRITY")
        val allEdges = note.incoming + note.outgoing
        if (allEdges.any { edge ->
                (edge.from != note.id && edge.to != note.id) ||
                !uuid.matches(edge.from) || !uuid.matches(edge.to) ||
                !relationType.matches(edge.type) ||
                edge.fromKind == "missing" || edge.toKind == "missing" ||
                edge.fromDeletedAt != null || edge.toDeletedAt != null
            }) reject("RELATION_INTEGRITY")
        if (note.incoming.any { it.to != note.id } || note.outgoing.any { it.from != note.id } ||
            note.incoming.map { Triple(it.from, it.to, it.type) }.toSet().size != note.incoming.size ||
            note.outgoing.map { Triple(it.from, it.to, it.type) }.toSet().size != note.outgoing.size) {
            reject("RELATION_INTEGRITY")
        }
        if (error == null) {
            sourceHash = try { sourceFingerprint(note) }
                catch (_: IllegalArgumentException) { reject("INVALID_UNICODE"); null }
        }
        val state = when {
            error != null -> "conflict"
            note.deletedAt != null -> "tombstoned"
            else -> "legacy_authority"
        }
        return Entry(note.id, note.revision, note.storedBodyHash, computed, sourceHash,
            state, error, note.sources.size, note.tags.size,
            note.incoming.size, note.outgoing.size,
            allEdges.distinctBy { Triple(it.from, it.to, it.type) }
                .count { it.fromKind == "file_ref" || it.toKind == "file_ref" })
    }

    fun audit(snapshot: Snapshot): Report {
        require(snapshot.schemaVersion in setOf(3, 4) && snapshot.capturedAt >= 0 &&
            snapshot.distinctIncidentRelationCount >= 0) { "UNSUPPORTED_SNAPSHOT" }
        val byId = snapshot.notes.associateBy { it.id }
        require(byId.size == snapshot.notes.size) { "DUPLICATE_NOTE_ID" }
        val allEdges = snapshot.notes.flatMap { it.incoming + it.outgoing }
        val distinctEdges = allEdges.distinctBy { Triple(it.from, it.to, it.type) }
        require(distinctEdges.size == snapshot.distinctIncidentRelationCount &&
            distinctEdges.all { edge ->
                (edge.fromKind != "note" || byId[edge.from]?.outgoing?.contains(edge) == true) &&
                (edge.toKind != "note" || byId[edge.to]?.incoming?.contains(edge) == true)
            }) { "RELATION_CLOSURE_INCOMPLETE" }
        val entries = snapshot.notes.map(::inspect).sortedBy { it.id }
        val tombstones = entries.count { it.state == "tombstoned" }
        return Report(FORMAT, snapshot.capturedAt, snapshot.schemaVersion,
            entries.size, entries.count { it.state == "legacy_authority" },
            0, 0, 0, tombstones, entries.count { it.state == "conflict" },
            tombstones, snapshot.distinctIncidentRelationCount, entries)
    }

    /** The full state hash matters: a same-revision note can acquire new INCOMING edges. */
    fun isSameSource(expected: Entry, latest: Entry): Boolean =
        expected.id == latest.id && expected.revision == latest.revision &&
            expected.sourceHash != null && expected.sourceHash == latest.sourceHash &&
            expected.state == "legacy_authority" && latest.state == "legacy_authority"
}
