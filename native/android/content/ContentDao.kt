package dev.omniflow.omniflow.content

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
internal interface ContentDao {
    @Query("SELECT * FROM home_projection_journal WHERE slot = 1")
    fun homeJournal(): HomeProjectionJournalEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertHomeJournal(journal: HomeProjectionJournalEntity)

    @Query("UPDATE home_projection_journal SET generation = generation + 1 WHERE slot = 1 AND generation < 9223372036854775807")
    fun advanceHomeGeneration(): Int

    @Query("""UPDATE home_projection_journal SET acknowledged_generation = :generation
        WHERE slot = 1 AND store_id = :storeId AND generation = :generation""")
    fun acknowledgeHomeGeneration(storeId: String, generation: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertItem(item: ContentItemEntity): Long

    @Query("SELECT * FROM content_item WHERE item_id = :itemId LIMIT 1")
    fun item(itemId: String): ContentItemEntity?

    @Query("SELECT * FROM source_link WHERE owner = :owner AND source_key = :sourceKey LIMIT 1")
    fun source(owner: String, sourceKey: String): SourceLinkEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertSource(source: SourceLinkEntity)

    @Query("SELECT * FROM source_link WHERE item_id = :itemId ORDER BY owner, source_key")
    fun sources(itemId: String): List<SourceLinkEntity>

    @Query("DELETE FROM source_link WHERE item_id = :itemId")
    fun clearSources(itemId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertTag(tag: TagEntity): Long

    @Query("SELECT * FROM tag WHERE normalized_name = :name LIMIT 1")
    fun tag(name: String): TagEntity?

    @Query("""
        SELECT t.* FROM tag AS t INNER JOIN content_tag AS ct ON ct.tag_id = t.tag_id
        WHERE ct.item_id = :itemId ORDER BY ct.position ASC
    """)
    fun tags(itemId: String): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertContentTag(tag: ContentTagEntity)

    @Query("DELETE FROM content_tag WHERE item_id = :itemId")
    fun clearTags(itemId: String)

    @Query("SELECT * FROM content_relation WHERE from_item_id = :itemId ORDER BY relation_type, to_item_id")
    fun outgoing(itemId: String): List<ContentRelationEntity>

    @Query("SELECT * FROM content_relation WHERE from_item_id = :from AND to_item_id = :to AND relation_type = :type LIMIT 1")
    fun relation(from: String, to: String, type: String): ContentRelationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertRelation(relation: ContentRelationEntity)

    @Query("DELETE FROM content_relation WHERE from_item_id = :itemId OR to_item_id = :itemId")
    fun clearRelations(itemId: String)

    @Query("""
        UPDATE content_item SET kind = :kind, title = :title, body = :body,
        body_format = :bodyFormat, body_state = :bodyState, body_coverage = :coverage,
        origin_url = :originUrl, source_label = :label, body_hash = :bodyHash,
        updated_at = :now, revision = :nextRevision
        WHERE item_id = :itemId AND revision = :expectedRevision AND deleted_at IS NULL
    """)
    fun replaceContent(
        itemId: String, expectedRevision: Long, nextRevision: Long,
        kind: String, title: String, body: String, bodyFormat: String,
        bodyState: String, coverage: String, originUrl: String?, label: String, bodyHash: String, now: Long
    ): Int

    @Query("""
        UPDATE content_item SET read_at = :readAt, favorite = :favorite,
            inbox_pending = :inboxPending,
        updated_at = :now, revision = :nextRevision
        WHERE item_id = :itemId AND revision = :expectedRevision AND deleted_at IS NULL
    """)
    fun changeFlags(
        itemId: String, expectedRevision: Long, nextRevision: Long,
        readAt: Long?, favorite: Boolean, inboxPending: Boolean, now: Long
    ): Int

    // Archived notes remain durable and reopenable; only active notes appear by default.
    @Query("""
        UPDATE content_item SET archived_at = :archivedAt, updated_at = :now,
            revision = :nextRevision
        WHERE item_id = :itemId AND kind = 'note'
          AND revision = :expectedRevision AND deleted_at IS NULL
    """)
    fun changeNoteArchive(
        itemId: String, expectedRevision: Long, nextRevision: Long,
        archivedAt: Long?, now: Long
    ): Int

    @Query("""
        UPDATE content_item SET updated_at = :now, revision = :nextRevision
        WHERE item_id = :itemId AND revision = :expectedRevision AND deleted_at IS NULL
    """)
    fun touch(itemId: String, expectedRevision: Long, nextRevision: Long, now: Long): Int

    @Query("""
        UPDATE content_item SET deleted_at = :now, updated_at = :now,
        revision = :nextRevision
        WHERE item_id = :itemId AND revision = :expectedRevision AND deleted_at IS NULL
    """)
    fun tombstone(itemId: String, expectedRevision: Long, nextRevision: Long, now: Long): Int

    @Query("""
        SELECT local_id AS localId, item_id AS itemId, kind, title,
               source_label AS sourceLabel, body_state AS bodyState,
               body_coverage AS bodyCoverage, revision, updated_at AS updatedAt,
               read_at AS readAt, favorite, c.inbox_pending AS inboxPending
        FROM content_item AS c
        WHERE c.deleted_at IS NULL
          AND ((:archivedOnly = 0 AND c.archived_at IS NULL)
            OR (:archivedOnly = 1 AND c.archived_at IS NOT NULL))
          AND (:kind IS NULL OR c.kind = :kind)
          AND (:favoriteOnly = 0 OR c.favorite = 1)
          AND (:inboxOnly = 0 OR c.inbox_pending = 1)
          AND (:unreadOnly = 0 OR c.read_at IS NULL)
          AND (:tagName IS NULL OR EXISTS (
              SELECT 1 FROM content_tag AS ct INNER JOIN tag AS t ON ct.tag_id = t.tag_id
              WHERE ct.item_id = c.item_id AND t.normalized_name = :tagName
          ))
          AND (:titlePattern IS NULL OR c.title LIKE :titlePattern ESCAPE '\')
          AND (:textPattern IS NULL OR c.title LIKE :textPattern ESCAPE '\' OR c.body LIKE :textPattern ESCAPE '\')
          AND (:beforeTime IS NULL OR c.updated_at < :beforeTime OR
              (c.updated_at = :beforeTime AND c.local_id < :beforeId))
        ORDER BY c.updated_at DESC, c.local_id DESC LIMIT :take
    """)
    fun page(
        kind: String?, favoriteOnly: Boolean, unreadOnly: Boolean,
        inboxOnly: Boolean, archivedOnly: Boolean, tagName: String?, titlePattern: String?,
        beforeTime: Long?, beforeId: Long?, take: Int, textPattern: String? = null
    ): List<ContentSummaryRow>

    /** Only the 120 most recent visible notes are considered for phonetic title/tag
     * suggestions. This is not a body scan and is deliberately not a full-corpus
     * phonetic index. FTS4 remains authoritative for saved-text retrieval. */
    @Query("""
        SELECT c.item_id AS itemId, c.title AS title,
            COALESCE((
                SELECT GROUP_CONCAT(t.display_name, ' | ')
                FROM content_tag AS ct INNER JOIN tag AS t ON ct.tag_id = t.tag_id
                WHERE ct.item_id = c.item_id
            ), '') AS tags
        FROM content_item AS c
        WHERE c.kind = 'note' AND c.deleted_at IS NULL AND c.archived_at IS NULL
        ORDER BY c.updated_at DESC, c.local_id DESC
        LIMIT :take
    """)
    fun memoTitleTagCandidates(take: Int): List<MemoTitleTagCandidate>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertFts(row: ContentFtsEntity)

    @Query("DELETE FROM content_fts WHERE rowid = :rowId")
    fun deleteFts(rowId: Long)

    @Query("SELECT * FROM index_state WHERE item_id = :itemId LIMIT 1")
    fun indexState(itemId: String): ContentIndexStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertIndexState(state: ContentIndexStateEntity)

    // Backfill is opt-in, lightweight and bounded: fetch IDs rather than materializing
    // every stored body in a single search request.
    @Query("""
        SELECT c.item_id FROM content_item AS c
        LEFT JOIN index_state AS s ON s.item_id = c.item_id
        WHERE c.deleted_at IS NULL AND c.archived_at IS NULL
          AND (s.item_id IS NULL OR s.indexed_revision != c.revision
               OR s.tokenizer_version != :tokenizerVersion OR s.state = 'pending')
        ORDER BY c.local_id ASC LIMIT :take
    """)
    fun pendingIndexItemIds(tokenizerVersion: Int, take: Int): List<String>

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM content_item AS c
            LEFT JOIN index_state AS s ON s.item_id = c.item_id
            WHERE c.deleted_at IS NULL AND c.archived_at IS NULL
              AND (s.item_id IS NULL OR s.indexed_revision != c.revision
                   OR s.tokenizer_version != :tokenizerVersion OR s.state = 'pending')
        )
    """)
    fun hasPendingIndex(tokenizerVersion: Int): Boolean

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM index_state AS s
            INNER JOIN content_item AS c ON c.item_id = s.item_id
            WHERE c.deleted_at IS NULL AND c.archived_at IS NULL
              AND s.indexed_revision = c.revision AND s.tokenizer_version = :tokenizerVersion
              AND s.state = 'failed'
        )
    """)
    fun hasFailedIndex(tokenizerVersion: Int): Boolean

    // Read/favorite and graph relations do not change indexed text.
    @Query("""
        UPDATE index_state SET indexed_revision = :nextRevision
        WHERE item_id = :itemId AND indexed_revision = :expectedRevision
          AND tokenizer_version = :tokenizerVersion AND state = 'indexed'
    """)
    fun carryIndexRevision(
        itemId: String, expectedRevision: Long, nextRevision: Long, tokenizerVersion: Int
    ): Int

    @Query("""
        SELECT c.local_id AS localId, c.item_id AS itemId, c.kind, c.title,
               c.body_hash AS bodyHash, c.source_label AS sourceLabel,
               c.body_state AS bodyState, c.body_coverage AS bodyCoverage,
               c.revision, c.updated_at AS updatedAt, c.read_at AS readAt, c.favorite,
                c.inbox_pending AS inboxPending
        FROM content_item AS c
        INNER JOIN content_fts ON content_fts.rowid = c.local_id
        INNER JOIN index_state AS s ON s.item_id = c.item_id
            AND s.indexed_revision = c.revision
            AND s.tokenizer_version = :tokenizerVersion
            AND s.state = 'indexed'
        WHERE content_fts MATCH :matchArgument
          AND c.deleted_at IS NULL AND c.archived_at IS NULL
          AND (:kind IS NULL OR c.kind = :kind)
          AND (:excludeKind IS NULL OR c.kind != :excludeKind)
          AND (:favoriteOnly = 0 OR c.favorite = 1)
          AND (:inboxOnly = 0 OR c.inbox_pending = 1)
          AND (:unreadOnly = 0 OR c.read_at IS NULL)
          AND (:tagName IS NULL OR EXISTS (
              SELECT 1 FROM content_tag AS ct INNER JOIN tag AS t ON ct.tag_id = t.tag_id
              WHERE ct.item_id = c.item_id AND t.normalized_name = :tagName
          ))
        ORDER BY c.updated_at DESC, c.local_id DESC
        LIMIT :take OFFSET :skip
    """)
    fun searchCandidates(
        matchArgument: String, tokenizerVersion: Int, kind: String?,
        excludeKind: String?, favoriteOnly: Boolean, unreadOnly: Boolean, inboxOnly: Boolean,
        tagName: String?, take: Int, skip: Int
    ): List<ContentSearchCandidateRow>

    @Query("SELECT * FROM content_command_receipt WHERE idempotency_key = :key LIMIT 1")
    fun receipt(key: String): ContentCommandReceiptEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertReceipt(receipt: ContentCommandReceiptEntity)
}
