package dev.omniflow.omniflow.content

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.concurrent.Callable

/** On-demand B05 read adapter. No DAO/UI pagination, no SAF or Room mutations. */
internal class S01LegacyNoteRoomSnapshot(private val database: ContentDatabase) {
    internal class Rejected(val code: String) : IllegalStateException(code)
    private val maxNotes = 2000
    private val maxTotalBodyBytes = 64 * 1024 * 1024L
    private val maxSourceRows = 20000
    private val maxTagRows = 64000
    private val maxRelationRows = 40000

    private class Working(val base: S01LegacyNoteAudit.Note) {
        val tags = mutableListOf<S01LegacyNoteAudit.Tag>()
        val sources = mutableListOf<S01LegacyNoteAudit.Source>()
        val incoming = mutableListOf<S01LegacyNoteAudit.Edge>()
        val outgoing = mutableListOf<S01LegacyNoteAudit.Edge>()
        fun complete() = base.copy(tags = tags.toList(), sources = sources.toList(),
            incoming = incoming.toList(), outgoing = outgoing.toList())
    }

    /** A single Room transaction protects notes, tombstones and BOTH directions
     * of content_relation from concurrent B05 writers. Nothing is committed to SAF.
     * The result becomes stale after the transaction ends and MUST be rechecked
     * by its complete per-note source fingerprint before staging/activation. */
    fun capture(capturedAt: Long = System.currentTimeMillis()): S01LegacyNoteAudit.Snapshot {
        require(capturedAt >= 0) { "INVALID_CAPTURE_TIME" }
        return database.runInTransaction(Callable {
            val sql = database.openHelper.writableDatabase
            if (sql.version != ContentDatabase.SCHEMA_VERSION) {
                throw Rejected("UNSUPPORTED_ROOM_SCHEMA")
            }
            val sourceCount = scalar(sql, "SELECT COUNT(*) FROM content_item WHERE kind='note'")
            if (sourceCount > maxNotes) throw Rejected("SOURCE_NOTE_LIMIT")
            val working = linkedMapOf<String, Working>()
            var totalBodyBytes = 0L
            sql.query("""
                SELECT item_id, revision, title, body, body_format, body_state, body_coverage,
                       origin_url, source_label, body_hash, created_at, updated_at, read_at,
                       favorite, inbox_pending, archived_at, deleted_at
                FROM content_item WHERE kind='note' ORDER BY item_id
            """.trimIndent()).use { cursor ->
                while (cursor.moveToNext()) {
                    val body = cursor.getString(3)
                    totalBodyBytes += body.toByteArray(Charsets.UTF_8).size.toLong()
                    if (totalBodyBytes > maxTotalBodyBytes) throw Rejected("SOURCE_BODY_LIMIT")
                    val id = cursor.getString(0)
                    val note = S01LegacyNoteAudit.Note(
                        id = id, revision = cursor.getLong(1), title = cursor.getString(2),
                        body = body, bodyFormat = cursor.getString(4),
                        bodyState = cursor.getString(5), bodyCoverage = cursor.getString(6),
                        originUrl = cursor.optionalString(7), sourceLabel = cursor.getString(8),
                        storedBodyHash = cursor.getString(9),
                        createdAt = cursor.getLong(10), updatedAt = cursor.getLong(11),
                        readAt = cursor.optionalLong(12), favorite = cursor.getInt(13) != 0,
                        inboxPending = cursor.getInt(14) != 0,
                        archivedAt = cursor.optionalLong(15), deletedAt = cursor.optionalLong(16),
                        tags = emptyList(), sources = emptyList(), incoming = emptyList(),
                        outgoing = emptyList()
                    )
                    if (working.put(id, Working(note)) != null) throw Rejected("DUPLICATE_SOURCE_ID")
                }
            }
            if (working.size.toLong() != sourceCount) throw Rejected("SOURCE_COUNT_DRIFT")
            scan(sql, maxTagRows, """
                SELECT ct.item_id, ct.tag_id, t.display_name, t.normalized_name, ct.position
                FROM content_tag AS ct
                LEFT JOIN tag AS t ON t.tag_id = ct.tag_id
                JOIN content_item AS n ON n.item_id = ct.item_id AND n.kind='note'
                ORDER BY ct.item_id, ct.position, ct.tag_id
            """.trimIndent()) { c ->
                val id = c.getString(0)
                val target = working[id] ?: throw Rejected("TAG_NOT_IN_SNAPSHOT")
                if (c.isNull(2) || c.isNull(3)) throw Rejected("MISSING_TAG_DEFINITION")
                target.tags.add(S01LegacyNoteAudit.Tag(
                    c.getString(1), c.getString(2), c.getString(3), c.getInt(4)))
            }
            scan(sql, maxSourceRows, """
                SELECT s.item_id, s.owner, s.source_key, s.captured_at,
                       s.source_revision, s.original_url
                FROM source_link AS s
                JOIN content_item AS n ON n.item_id = s.item_id AND n.kind='note'
                ORDER BY s.item_id, s.owner, s.source_key
            """.trimIndent()) { c ->
                val id = c.getString(0)
                val target = working[id] ?: throw Rejected("SOURCE_LINK_NOT_IN_SNAPSHOT")
                target.sources.add(S01LegacyNoteAudit.Source(
                    c.getString(1), c.getString(2), c.getLong(3),
                    c.optionalString(4), c.optionalString(5)))
            }
            val relations = scan(sql, maxRelationRows, """
                SELECT r.from_item_id, r.to_item_id, r.relation_type,
                       f.kind, t.kind, f.deleted_at, t.deleted_at
                FROM content_relation AS r
                LEFT JOIN content_item AS f ON f.item_id = r.from_item_id
                LEFT JOIN content_item AS t ON t.item_id = r.to_item_id
                WHERE f.kind='note' OR t.kind='note'
                ORDER BY r.from_item_id, r.to_item_id, r.relation_type
            """.trimIndent()) { c ->
                val edge = S01LegacyNoteAudit.Edge(
                    from = c.getString(0), to = c.getString(1), type = c.getString(2),
                    fromKind = c.optionalString(3) ?: "missing",
                    toKind = c.optionalString(4) ?: "missing",
                    fromDeletedAt = c.optionalLong(5), toDeletedAt = c.optionalLong(6)
                )
                if (edge.fromKind == "note") {
                    (working[edge.from] ?: throw Rejected("OUTGOING_NOT_IN_SNAPSHOT"))
                        .outgoing.add(edge)
                }
                if (edge.toKind == "note") {
                    (working[edge.to] ?: throw Rejected("INCOMING_NOT_IN_SNAPSHOT"))
                        .incoming.add(edge)
                }
            }
            S01LegacyNoteAudit.Snapshot(ContentDatabase.SCHEMA_VERSION,
                capturedAt, working.values.map(Working::complete), relations)
        })
    }

    fun audit(capturedAt: Long = System.currentTimeMillis()): S01LegacyNoteAudit.Report =
        S01LegacyNoteAudit.audit(capture(capturedAt))

    private fun scalar(sql: SupportSQLiteDatabase, query: String): Long =
        sql.query(query).use { cursor ->
            if (!cursor.moveToFirst()) throw Rejected("SOURCE_COUNT_UNAVAILABLE")
            cursor.getLong(0)
        }

    private fun scan(sql: SupportSQLiteDatabase, maxRows: Int, query: String,
                     accept: (Cursor) -> Unit): Int {
        var count = 0
        sql.query(query).use { cursor ->
            while (cursor.moveToNext()) {
                if (++count > maxRows) throw Rejected("SOURCE_JOIN_LIMIT")
                accept(cursor)
            }
        }
        return count
    }

    private fun Cursor.optionalString(index: Int): String? =
        if (isNull(index)) null else getString(index)
    private fun Cursor.optionalLong(index: Int): Long? =
        if (isNull(index)) null else getLong(index)
}