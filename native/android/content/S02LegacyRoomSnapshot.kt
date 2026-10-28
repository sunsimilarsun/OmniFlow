package dev.omniflow.omniflow.content

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.Locale
import java.util.concurrent.Callable

/**
 * B1 on-demand, read-only adapter over the EXISTING B05 Room v3 database.
 *
 * Never called from Application, Router/Home first frame, or WorkManager. The
 * shared ContentRepository/Dao/Database remain unchanged. The SINGLE Room
 * transaction captures article/excerpt item state, original tag IDs/positions,
 * all source tuples and BOTH incident relation directions. B2 must re-capture
 * and compare fingerprints immediately before staging; a transaction ends here,
 * so this is not a durable writer freeze or file authority receipt.
 */
internal class S02LegacyRoomSnapshot(private val database: ContentDatabase) {
    internal class Refused(val code: String) : IllegalStateException(code)

    private val maxItems = 2000
    private val maxTagRows = 64000
    private val maxSourceRows = 20000
    private val maxIncidentEdges = 40000
    private val maxBodyBytes = 64L * 1024 * 1024
    private val maxAnchorLookups = 2000

    private val eligible = """(
        c.kind IN ('web','rss','ai_summary')
        OR (c.kind='note' AND EXISTS (
            SELECT 1 FROM source_link AS ex
            WHERE ex.item_id=c.item_id AND ex.owner='b10_excerpt'
        ))
    )""".trimIndent()

    private val itemFields = """
        item_id, kind, title, body, body_format, body_state, body_coverage,
        origin_url, source_label, body_hash, revision, created_at, updated_at,
        read_at, favorite, inbox_pending, archived_at, deleted_at
    """.trimIndent()

    private class Working(val record: ContentRecord) {
        val tags = mutableListOf<S02TagBinding>()
        val sources = mutableListOf<S02SourceLink>()
        val outgoing = mutableListOf<S02Relation>()
        val incoming = mutableListOf<S02IncomingRelation>()

        fun sealed(): S02CompleteRecord {
            val original = record.content
            val withTags = ContentContract.validate(ContentDraft(
                original.kind, original.title, original.body, original.bodyState,
                original.coverage, original.originUrl, original.sourceLabel,
                tags.sortedBy { it.position }.map { it.displayName }, original.bodyFormat
            ))
            if (withTags.bodyHash != original.bodyHash)
                throw Refused("SOURCE_BODY_HASH_CHANGED")
            val complete = record.copy(content = withTags)
            return S02CompleteRecordCodec.seal(
                S02OpenContentCodec.fromB05(complete, sources.toList(), outgoing.toList()),
                tags.sortedBy { it.position }, incoming.toList()
            )
        }
    }

    internal data class Capture(
        val capturedAt: Long,
        val evidence: S02SnapshotEvidence,
        val pages: List<S02CompleteSnapshotPage>,
        val audit: S02AuditReport,
        val undecidableDeletedNoteCount: Int,
        val originalB05ItemCount: Long
    ) {
        val fileCandidateCount: Int get() = audit.proposedFiles.size
        // This is not a provider file receipt or authority state.
        val readyForS00Integration: Boolean get() =
            !audit.partial && audit.sourceCount == pages.sumOf { it.records.size }
    }

    private fun kind(raw: String): ContentKind = try {
        ContentKind.valueOf(raw.uppercase(Locale.ROOT))
    } catch (_: Exception) { throw Refused("UNKNOWN_SOURCE_KIND") }

    private fun state(raw: String): BodyState = try {
        BodyState.valueOf(raw.uppercase(Locale.ROOT))
    } catch (_: Exception) { throw Refused("UNKNOWN_SOURCE_BODY_STATE") }

    private fun coverage(raw: String): BodyCoverage = try {
        BodyCoverage.valueOf(raw.uppercase(Locale.ROOT))
    } catch (_: Exception) { throw Refused("UNKNOWN_SOURCE_COVERAGE") }

    private fun Cursor.readRecord(): ContentRecord {
        val id = getString(0)
        val draft = ContentDraft(
            kind(getString(1)), getString(2), getString(3),
            state(getString(5)), coverage(getString(6)),
            optionalString(7), getString(8), emptyList(), getString(4)
        )
        val validated = try { ContentContract.validate(draft) }
        catch (_: ContentRejected) { throw Refused("INVALID_SOURCE_CONTENT") }
        if (getString(9) != validated.bodyHash) throw Refused("SOURCE_BODY_HASH_MISMATCH")
        val itemId = try { ContentContract.uuid(id) }
        catch (_: ContentRejected) { throw Refused("INVALID_SOURCE_ID") }
        if (id != itemId) throw Refused("NON_CANONICAL_SOURCE_ID")
        val row = ContentRecord(
            id, getLong(10), getLong(11), getLong(12), validated,
            optionalLong(13), boolean(14), boolean(15),
            optionalLong(16), optionalLong(17)
        )
        if (row.revision < 1L || row.createdAt < 0L ||
            row.updatedAt < row.createdAt || listOfNotNull(
                row.readAt, row.archivedAt, row.deletedAt
            ).any { it < 0L }) throw Refused("INVALID_SOURCE_TIMES")
        return row
    }

    private fun Cursor.boolean(column: Int): Boolean =
        when (getInt(column)) {
            0 -> false
            1 -> true
            else -> throw Refused("INVALID_SOURCE_FLAGS")
        }

    private fun Cursor.optionalString(i: Int): String? =
        if (isNull(i)) null else getString(i)

    private fun Cursor.optionalLong(i: Int): Long? =
        if (isNull(i)) null else getLong(i)

    private fun scalar(sql: SupportSQLiteDatabase, query: String): Long =
        sql.query(query).use { c ->
            if (!c.moveToFirst()) throw Refused("SOURCE_COUNT_UNAVAILABLE")
            c.getLong(0)
        }

    private fun scan(sql: SupportSQLiteDatabase, limit: Int,
                     query: String, visit: (Cursor) -> Unit): Int {
        var count = 0
        sql.query(query).use { c ->
            while (c.moveToNext()) {
                if (++count > limit) throw Refused("SOURCE_JOIN_LIMIT")
                visit(c)
            }
        }
        return count
    }

    private fun sourceRecord(sql: SupportSQLiteDatabase, id: String): ContentRecord? {
        sql.query(
            "SELECT $itemFields FROM content_item WHERE item_id = ? LIMIT 1",
            arrayOf(id)
        ).use { c -> return if (c.moveToFirst()) c.readRecord() else null }
    }

    /** Captures selected S02 data and external graph endpoints within ONE Room
     * transaction. The values are bounded and all partial cases fail closed.
     * No mutation to B05, Room schema, index_state, or SAF takes place. */
    fun capture(capturedAt: Long = System.currentTimeMillis(),
                pageSize: Int = 64): Capture {
        if (capturedAt < 0L || pageSize !in 1..100)
            throw Refused("INVALID_CAPTURE_ARGUMENTS")
        return database.runInTransaction(Callable {
            val sql = database.openHelper.writableDatabase
            if (sql.version != ContentDatabase.SCHEMA_VERSION || sql.version !in setOf(3, 4))
                throw Refused("UNSUPPORTED_B05_SCHEMA")

            val count = scalar(sql, "SELECT COUNT(*) FROM content_item AS c WHERE $eligible")
            if (count > maxItems) throw Refused("SOURCE_ITEM_LIMIT")
            val totalInB05 = scalar(sql, "SELECT COUNT(*) FROM content_item")
            val invalidKinds = scalar(sql, """
                SELECT COUNT(*) FROM content_item
                WHERE kind NOT IN ('web','rss','note','ai_summary','file_ref','media_ref')
            """.trimIndent())
            if (invalidKinds != 0L) throw Refused("UNKNOWN_SOURCE_KIND")
            // B05 delete() clears source_link/tag/relation before leaving the
            // tombstone. An already-deleted NOTE cannot reliably be classified
            // as a former B10 excerpt. Preserve this uncertainty in the audit.
            val unknownDeleted = scalar(sql, """
                SELECT COUNT(*) FROM content_item AS c
                WHERE c.kind='note' AND c.deleted_at IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM source_link AS ex
                    WHERE ex.item_id=c.item_id AND ex.owner='b10_excerpt')
            """.trimIndent())
            if (unknownDeleted > Int.MAX_VALUE) throw Refused("UNKNOWN_TOMBSTONE_LIMIT")

            val working = linkedMapOf<String, Working>()
            var bodyBytes = 0L
            scan(sql, maxItems, """
                SELECT $itemFields FROM content_item AS c
                WHERE $eligible ORDER BY c.item_id
            """.trimIndent()) { cursor ->
                val record = cursor.readRecord()
                bodyBytes += record.content.body.toByteArray(Charsets.UTF_8).size
                if (bodyBytes > maxBodyBytes) throw Refused("SOURCE_BODY_BUDGET")
                if (working.put(record.itemId, Working(record)) != null)
                    throw Refused("DUPLICATE_SOURCE_ID")
            }
            if (working.size.toLong() != count) throw Refused("SOURCE_COUNT_DRIFT")

            scan(sql, maxTagRows, """
                SELECT ct.item_id, ct.tag_id, t.display_name, t.normalized_name,
                       ct.position
                FROM content_tag AS ct
                JOIN content_item AS c ON c.item_id=ct.item_id
                LEFT JOIN tag AS t ON t.tag_id=ct.tag_id
                WHERE $eligible
                ORDER BY ct.item_id, ct.position, ct.tag_id
            """.trimIndent()) { cursor ->
                val w = working[cursor.getString(0)]
                    ?: throw Refused("TAG_OUTSIDE_SNAPSHOT")
                if (cursor.isNull(2) || cursor.isNull(3))
                    throw Refused("MISSING_TAG_DEFINITION")
                w.tags.add(S02TagBinding(
                    cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), cursor.getInt(4)
                ))
            }
            scan(sql, maxSourceRows, """
                SELECT s.item_id, s.owner, s.source_key, s.source_revision,
                       s.captured_at, s.original_url
                FROM source_link AS s
                JOIN content_item AS c ON c.item_id=s.item_id
                WHERE $eligible
                ORDER BY s.item_id, s.owner, s.source_key
            """.trimIndent()) { cursor ->
                val w = working[cursor.getString(0)]
                    ?: throw Refused("SOURCE_LINK_OUTSIDE_SNAPSHOT")
                w.sources.add(S02SourceLink(
                    cursor.getString(1), cursor.getString(2),
                    cursor.optionalString(3), cursor.getLong(4),
                    cursor.optionalString(5)
                ))
            }

            val externals = linkedSetOf<String>()
            val brokenEdges = linkedSetOf<String>()
            scan(sql, maxIncidentEdges, """
                SELECT r.from_item_id, r.to_item_id, r.relation_type,
                       f.deleted_at, t.deleted_at, f.item_id, t.item_id
                FROM content_relation AS r
                LEFT JOIN content_item AS f ON f.item_id=r.from_item_id
                LEFT JOIN content_item AS t ON t.item_id=r.to_item_id
                WHERE r.from_item_id IN (
                    SELECT c.item_id FROM content_item AS c WHERE $eligible
                ) OR r.to_item_id IN (
                    SELECT c.item_id FROM content_item AS c WHERE $eligible
                )
                ORDER BY r.from_item_id, r.to_item_id, r.relation_type
            """.trimIndent()) { cursor ->
                val from = cursor.getString(0)
                val to = cursor.getString(1)
                val relationType = cursor.getString(2)
                val out = working[from]
                val into = working[to]
                if (out == null && into == null) throw Refused("RELATION_OUTSIDE_SNAPSHOT")
                if (cursor.isNull(5) || cursor.isNull(6)) {
                    brokenEdges += "RELATION_ENDPOINT_MISSING"
                } else if (!cursor.isNull(3) || !cursor.isNull(4)) {
                    brokenEdges += "RELATION_ENDPOINT_TOMBSTONED"
                }
                out?.outgoing?.add(S02Relation(to, relationType))
                into?.incoming?.add(S02IncomingRelation(from, relationType))
                if (out == null && cursor.isNull(3) && !cursor.isNull(5)) externals.add(from)
                if (into == null && cursor.isNull(4) && !cursor.isNull(6)) externals.add(to)
            }

            val values = try { working.values.map { it.sealed() } }
            catch (e: S02Rejected) { throw Refused(e.code) }
            catch (e: ContentRejected) { throw Refused("INVALID_SOURCE_CONTENT") }

            val byId = working.mapValues { it.value.record }
            val anchorRecords = linkedMapOf<String, ContentRecord?>()
            var lookups = 0
            for (value in values) {
                val anchor = value.content.anchor ?: continue
                if (!anchorRecords.containsKey(anchor.sourceItemId)) {
                    if (++lookups > maxAnchorLookups) throw Refused("ANCHOR_LOOKUP_LIMIT")
                    anchorRecords[anchor.sourceItemId] = byId[anchor.sourceItemId]
                        ?: sourceRecord(sql, anchor.sourceItemId)
                }
            }

            val sourceFingerprintList = values.joinToString("\n") {
                it.content.itemId + ":" + it.sourceFingerprint
            }
            val externalAnchorFacts = anchorRecords.entries.sortedBy { it.key }
                .joinToString("\n") { (id, record) ->
                    id + ":" + (record?.revision?.toString() ?: "missing") +
                        ":" + (record?.content?.bodyHash ?: "missing") +
                        ":" + (record?.deletedAt?.toString() ?: "none")
                }
            val watermark = ContentContract.sha256(
                "omniflow.s02.room-snapshot.v1\nschema=3\ncount=$count\n" +
                    sourceFingerprintList + "\nanchorFacts\n" + externalAnchorFacts
            )
            val snapshotId = "s02-b05-v3-" + watermark.take(32)
            val evidence = S02SnapshotEvidence(
                snapshotId, watermark, values.size, true, sourceSchemaVersion = sql.version
            )
            val pages = if (values.isEmpty()) listOf(
                S02CompleteSnapshotPage(snapshotId, watermark, 0, true, emptyList())
            ) else values.chunked(pageSize).mapIndexed { index, page ->
                S02CompleteSnapshotPage(snapshotId, watermark, index,
                    (index + 1) * pageSize >= values.size, page)
            }
            val inspected = S02CompleteSnapshotAudit.inspect(
                evidence, pages, knownExternalIds = externals,
                sourceRecords = anchorRecords
            )
            val reasons = linkedSetOf<String>()
            reasons.addAll(inspected.reasons)
            reasons.addAll(brokenEdges)
            if (unknownDeleted > 0L) reasons += "DELETED_NOTE_SUBTYPE_UNRECOVERABLE"
            Capture(capturedAt, evidence, pages,
                inspected.copy(partial = reasons.isNotEmpty(), reasons = reasons.toList()),
                unknownDeleted.toInt(), totalInB05)
        })
    }
}
